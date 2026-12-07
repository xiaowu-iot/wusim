package io.github.xiaowuiot.wusim.core;

import io.github.xiaowuiot.wusim.core.http.CoreServer;
import io.github.xiaowuiot.wusim.core.update.UpdateTool;
import io.github.xiaowuiot.wusim.engine.SimulatorApplication;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 内核入口。
 * <p>
 * 启动后在标准输出打一行 {@code WUSIM_READY {...}}，外壳读到这一行就知道端口和令牌，把窗口导航过去。
 * 退出码：0 正常退出，42 请求外壳重启（自动更新装好以后）。
 */
public final class WusimCore {

    public static final int EXIT_RESTART = 42;

    /** 从进程启动到服务就绪的毫秒数 */
    public static volatile long startupMs = -1;

    private WusimCore() {
    }

    public static void main(String[] args) throws Exception {
        // 标准输出给外壳读，固定 UTF-8，不跟系统控制台的编码走
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        if (args.length > 0 && "update-tool".equals(args[0])) {
            UpdateTool.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && "sim".equals(args[0])) {
            // 命令行模拟器（原 vehicle-hub-simulator），日志级别由它自己按 --log 设置
            SimulatorApplication.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && "platform".equals(args[0])) {
            // 简易 808 平台，本机联调用
            System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
            DevPlatform.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        // 界面模式：第三方库只把警告以上写到标准错误，外壳会转存到 shell.log
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "warn");
        System.setProperty("org.slf4j.simpleLogger.logFile", "System.err");
        CoreOptions opt = CoreOptions.parse(args);
        Core.openLog(opt.dataDir);

        CoreServer server = new CoreServer(opt);
        int port = server.start();
        // 退出（关窗口、自动更新重启）时先停模拟终端，鉴权码和车辆状态落盘
        Runtime.getRuntime().addShutdownHook(new Thread(server::stopSimulation, "stop-simulation"));
        startupMs = startupMillis();

        Map<String, Object> ready = new LinkedHashMap<>();
        ready.put("port", port);
        ready.put("token", opt.token);
        ready.put("url", "http://127.0.0.1:" + port + "/?token=" + opt.token);
        ready.put("version", Core.VERSION);
        ready.put("startupMs", startupMs);
        // 这一行给外壳读，格式固定，不要改
        System.out.println("WUSIM_READY " + Core.JSON.writeValueAsString(ready));
        System.out.flush();
        Core.log("Wusim 内核 " + Core.VERSION + " 已就绪，端口 " + port + "，启动用时 " + startupMs + " ms，"
                + "edition=" + opt.edition + " shell=" + opt.shell + " java=" + System.getProperty("java.version"));

        if (opt.selfTest) {
            boolean ok = selfTest(port, opt.token);
            Core.log(ok ? "自检通过" : "自检失败");
            System.exit(ok ? 0 : 1);
        }
        if (opt.openBrowser) {
            openBrowser(String.valueOf(ready.get("url")));
            watchIdle(server);
        }
    }

    /** 从进程启动到现在的毫秒数（包括 JVM 自己的启动时间） */
    static long startupMillis() {
        return ProcessHandle.current().info().startInstant()
                .map(s -> Duration.between(s, Instant.now()).toMillis())
                .orElse(-1L);
    }

    /** 浏览器模式：界面全关掉 60 秒后内核自己退出，免得留一个后台进程 */
    private static void watchIdle(CoreServer server) {
        ScheduledExecutorService s = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "idle-watch");
            t.setDaemon(true);
            return t;
        });
        long[] idleSince = {System.currentTimeMillis()};
        s.scheduleAtFixedRate(() -> {
            if (server.clientCount() > 0) {
                idleSince[0] = System.currentTimeMillis();
                return;
            }
            long idle = System.currentTimeMillis() - idleSince[0];
            long limit = server.everConnected() ? 60_000 : 180_000;
            if (idle > limit) {
                Core.log("浏览器界面已关闭，内核退出");
                System.exit(0);
            }
        }, 5, 5, TimeUnit.SECONDS);
    }

    static void openBrowser(String url) {
        // 系统没有默认浏览器时，用户可以从日志里复制这个地址手动打开（日志在用户自己的数据目录里）
        Core.log("界面地址：" + url);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            ProcessBuilder pb;
            if (os.contains("win")) {
                pb = new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url);
            } else if (os.contains("mac")) {
                pb = new ProcessBuilder("open", url);
            } else {
                pb = new ProcessBuilder("xdg-open", url);
            }
            pb.start();
            Core.log("已用系统浏览器打开界面");
        } catch (Exception e) {
            Core.log("打不开浏览器，请手动访问 " + url + "：" + e.getMessage());
        }
    }

    /** 把主要接口都走一遍：打包时用精简 JRE 跑一次，确认需要的模块都在 */
    private static boolean selfTest(int port, String token) throws Exception {
        if (io.github.xiaowuiot.wusim.core.update.UpdateSignature.bundledKey() == null) {
            throw new IllegalStateException("自检失败：读不出更新公钥（缺 jdk.crypto.ec 模块或公钥文件）");
        }
        HttpClient c = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        String[][] calls = {
                {"GET", "/api/health", null},
                {"GET", "/api/templates?protocol=jt808", null},
                {"GET", "/api/wb/catalog", null},
                {"GET", "/api/wb/schema?id=0x0200", null},
                {"GET", "/api/devices", null},
                {"GET", "/api/logs", null},
                {"POST", "/api/build", "{\"protocol\":\"jt808\",\"messageId\":\"0x0200\",\"values\":{\"version\":\"2019\",\"phone\":\"13800000001\",\"serial\":\"1\"}}"},
                {"POST", "/api/inspect", "{\"hex\":\"7E 00 02 00 00 01 38 00 00 00 01 00 01 3B 7E\"}"},
                {"GET", "/", null},
        };
        for (String[] call : calls) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + call[1])).header("X-Wusim-Token", token);
            if ("POST".equals(call[0])) {
                b.POST(HttpRequest.BodyPublishers.ofString(call[2])).header("Content-Type", "application/json");
            }
            HttpResponse<String> r = c.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Core.log("自检 " + call[0] + " " + call[1] + " → " + r.statusCode());
            if (r.statusCode() != 200) {
                return false;
            }
        }
        return true;
    }
}
