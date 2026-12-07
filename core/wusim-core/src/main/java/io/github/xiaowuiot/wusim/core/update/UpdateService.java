package io.github.xiaowuiot.wusim.core.update;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.PublicKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 检查和安装更新。
 * <p>
 * 免安装版的目录：
 * <pre>
 * Wusim.exe            外壳
 * portable             标记文件
 * current.json         {"app":"0.1.0","runtime":"21.0.9","shell":"0.1.0","previous":{...}}
 * app/0.1.0/           内核 jar、前端 web/、AppCDS 归档
 * runtime/21.0.9/      精简 JRE
 * data/                用户数据，更新不碰
 * update/              下载缓存
 * </pre>
 * 只下载版本变了的组件；装好后改 current.json（记下 previous 供外壳回滚），内核以退出码 42 退出，外壳重启自己。
 * 外壳 exe 正在运行，不能删但能改名：先把旧的改成 Wusim.exe.old，再放新的。
 */
public final class UpdateService {

    private final CoreOptions opt;
    private final Consumer<Map<String, ?>> push;
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .connectTimeout(Duration.ofSeconds(15))
            .build();
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile JsonNode lastLatest;
    private volatile String lastStage = "idle";

    public UpdateService(CoreOptions opt, Consumer<Map<String, ?>> push) {
        this.opt = opt;
        this.push = push;
        Thread t = new Thread(this::cleanup, "update-cleanup");
        t.setDaemon(true);
        t.start();
    }

    public static String platform() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String o = os.contains("win") ? "windows" : os.contains("mac") ? "macos" : "linux";
        String a = arch.equals("amd64") || arch.equals("x86_64") ? "x86_64" : arch.equals("aarch64") || arch.equals("arm64") ? "aarch64" : arch;
        return o + "-" + a;
    }

    public Map<String, Object> check() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(opt.updateUrl))
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", "Wusim/" + Core.VERSION)
                .GET().build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IOException("检查更新失败，HTTP " + res.statusCode());
        }
        JsonNode latest = Core.JSON.readTree(res.body());
        lastLatest = latest;
        String v = latest.path("version").asText();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("current", Core.VERSION);
        m.put("latest", v);
        m.put("available", SemVer.compare(v, Core.VERSION) > 0);
        m.put("notes", latest.path("notes"));
        m.put("date", latest.path("date").asText());
        m.put("edition", opt.edition);
        m.put("platform", platform());
        m.put("canAutoInstall", canAutoInstall(latest));
        m.put("stage", lastStage);
        return m;
    }

    private boolean portableWritable() {
        return "portable".equals(opt.edition) && opt.baseDir != null && Files.isWritable(opt.baseDir);
    }

    private boolean canAutoInstall(JsonNode latest) {
        return portableWritable() && UpdateSignature.bundledKey() != null
                && latest.path("platforms").path(platform()).path("portable").path("components").isArray();
    }

    /** 后台下载安装，进度通过 WebSocket 推给界面 */
    public Map<String, Object> applyAsync() {
        JsonNode latest = lastLatest;
        if (latest == null) {
            return Map.of("ok", false, "error", "先检查更新");
        }
        if (!canAutoInstall(latest)) {
            return Map.of("ok", false, "error", "这个版本不能自动安装，请到下载页手动下载");
        }
        if (!running.compareAndSet(false, true)) {
            return Map.of("ok", false, "error", "正在更新");
        }
        Thread t = new Thread(() -> {
            try {
                install(latest);
            } catch (Exception e) {
                Core.log("更新失败：" + e);
                stage("error", null, 0, e.getMessage());
            } finally {
                running.set(false);
            }
        }, "update");
        t.setDaemon(true);
        t.start();
        return Map.of("ok", true);
    }

    private void install(JsonNode latest) throws Exception {
        PublicKey key = UpdateSignature.bundledKey();
        Path base = opt.baseDir;
        ObjectNode current = readCurrent(base);
        List<JsonNode> todo = new ArrayList<>();
        for (JsonNode c : latest.path("platforms").path(platform()).path("portable").path("components")) {
            String name = c.path("name").asText();
            if (!List.of("app", "runtime", "shell").contains(name)) {
                throw new IOException("不认识的组件：" + name);
            }
            if (!c.path("version").asText().equals(current.path(name).asText())) {
                todo.add(c);
            }
        }
        if (todo.isEmpty()) {
            stage("ready", null, 100, "已经是最新的组件");
            return;
        }
        Path dl = Files.createDirectories(base.resolve("update"));
        ObjectNode next = current.deepCopy();
        next.remove("previous");
        for (JsonNode c : todo) {
            String name = c.path("name").asText();
            String ver = c.path("version").asText();
            Path zip = dl.resolve(name + "-" + ver + ".zip");
            download(c.path("url").asText(), zip, name, c.path("size").asLong(0));

            stage("verify", name, 100, null);
            String sha = UpdateSignature.sha256(zip);
            if (!sha.equalsIgnoreCase(c.path("sha256").asText())) {
                Files.deleteIfExists(zip);
                throw new IOException(name + " 的 SHA-256 对不上，下载的文件可能不完整");
            }
            if (!UpdateSignature.verify(key, name, ver, sha, c.path("sig").asText())) {
                Files.deleteIfExists(zip);
                throw new IOException(name + " 的签名校验失败，已丢弃");
            }

            stage("install", name, 100, null);
            switch (name) {
                case "app" -> unzipInto(zip, base.resolve("app").resolve(ver));
                case "runtime" -> unzipInto(zip, base.resolve("runtime").resolve(ver));
                default -> swapShell(zip, base, ver);
            }
            next.put(name, ver);
            Files.deleteIfExists(zip);
        }
        ObjectNode prev = current.deepCopy();
        prev.remove("previous");
        next.set("previous", prev);
        Path tmp = base.resolve("current.json.tmp");
        Files.writeString(tmp, Core.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(next));
        Files.move(tmp, base.resolve("current.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Core.log("更新已安装：" + next + "，等待重启");
        stage("ready", null, 100, latest.path("version").asText());
    }

    private void download(String url, Path to, String name, long expected) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(30))
                .header("User-Agent", "Wusim/" + Core.VERSION).GET().build();
        HttpResponse<InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() != 200) {
            throw new IOException("下载 " + name + " 失败，HTTP " + res.statusCode());
        }
        long total = res.headers().firstValueAsLong("Content-Length").orElse(expected);
        Path part = to.resolveSibling(to.getFileName() + ".part");
        try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(part)) {
            byte[] buf = new byte[64 * 1024];
            long done = 0;
            long lastPush = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastPush > 200) {
                    lastPush = now;
                    stage("download", name, total > 0 ? (int) (done * 100 / total) : -1, done + "/" + total);
                }
            }
        }
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING);
        stage("download", name, 100, null);
    }

    private static void unzipInto(Path zip, Path target) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        deleteTree(tmp);
        Files.createDirectories(tmp);
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                Path p = tmp.resolve(e.getName()).normalize();
                if (!p.startsWith(tmp)) {
                    throw new IOException("压缩包里有非法路径：" + e.getName());
                }
                if (e.isDirectory()) {
                    Files.createDirectories(p);
                } else {
                    Files.createDirectories(p.getParent());
                    Files.copy(in, p, StandardCopyOption.REPLACE_EXISTING);
                    if (p.getParent().getFileName().toString().equals("bin")) {
                        p.toFile().setExecutable(true);
                    }
                }
            }
        }
        deleteTree(target);
        Files.move(tmp, target);
    }

    private static void swapShell(Path zip, Path base, String ver) throws IOException {
        Path dir = base.resolve("update").resolve("shell-" + ver);
        unzipInto(zip, dir);
        String exe = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "Wusim.exe" : "wusim";
        Path fresh = dir.resolve(exe);
        if (!Files.isRegularFile(fresh)) {
            throw new IOException("外壳更新包里没有 " + exe);
        }
        Path cur = base.resolve(exe);
        Path old = base.resolve(exe + ".old");
        try {
            Files.deleteIfExists(old);
        } catch (IOException e) {
            old = base.resolve(exe + ".old-" + System.currentTimeMillis());
        }
        if (Files.exists(cur)) {
            Files.move(cur, old);
        }
        Files.move(fresh, cur);
        cur.toFile().setExecutable(true);
        deleteTree(dir);
    }

    private static ObjectNode readCurrent(Path base) throws IOException {
        Path f = base.resolve("current.json");
        if (!Files.isRegularFile(f)) {
            throw new IOException("找不到 current.json，不是免安装版的目录结构");
        }
        return (ObjectNode) Core.JSON.readTree(f.toFile());
    }

    /** 启动 10 秒后清理：旧的 AppCDS 归档（所有版本类型）；免安装版再清旧版本目录和改了名的旧外壳 */
    private void cleanup() {
        try {
            Thread.sleep(10_000);
        } catch (InterruptedException e) {
            return;
        }
        cleanupCds();
        if (portableWritable()) {
            cleanupVersions();
        }
    }

    /** 外壳按「core-内核版本-JRE版本.jsa」在数据目录生成归档，每个版本 20 MB 左右，只留当前这一个 */
    private void cleanupCds() {
        Path dir = opt.dataDir.resolve("cds");
        String keep = "core-" + Core.VERSION + "-" + System.getProperty("java.version") + ".jsa";
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "core-*.jsa")) {
            for (Path p : ds) {
                if (!p.getFileName().toString().equals(keep)) {
                    Files.deleteIfExists(p);
                    Core.log("清理旧的 AppCDS 归档 " + p.getFileName());
                }
            }
        } catch (IOException e) {
            // 目录不存在或删不掉，下次再清
        }
    }

    private void cleanupVersions() {
        try {
            Path base = opt.baseDir;
            ObjectNode cur = readCurrent(base);
            for (String kind : List.of("app", "runtime")) {
                Path dir = base.resolve(kind);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                String keep1 = cur.path(kind).asText();
                String keep2 = cur.path("previous").path(kind).asText();
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
                    for (Path p : ds) {
                        String n = p.getFileName().toString();
                        if (!n.equals(keep1) && !n.equals(keep2)) {
                            deleteTree(p);
                            Core.log("清理旧版本 " + kind + "/" + n);
                        }
                    }
                }
            }
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(base, "*.old*")) {
                for (Path p : ds) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // 旧外壳还没完全退出，下次再删
                    }
                }
            }
        } catch (Exception e) {
            Core.log("清理旧版本时出错：" + e.getMessage());
        }
    }

    private void stage(String stage, String component, int percent, String message) {
        lastStage = stage;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "update");
        m.put("stage", stage);
        m.put("component", component);
        m.put("percent", percent);
        m.put("message", message);
        push.accept(m);
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        Files.walkFileTree(p, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
