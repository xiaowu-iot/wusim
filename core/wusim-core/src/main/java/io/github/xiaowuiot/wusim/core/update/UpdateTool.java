package io.github.xiaowuiot.wusim.core.update;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.xiaowuiot.wusim.core.Core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.time.LocalDate;
import java.util.Base64;

/**
 * 发布用的小工具：{@code java -jar wusim-core.jar update-tool 命令 ...}
 *
 * <pre>
 * keygen 私钥文件                      生成一对密钥，私钥写到文件，公钥打印出来（放进 update-public-key.txt）
 * manifest 选项...                     给各组件签名，生成 latest.json
 *   --version 0.1.0 --platform windows-x86_64 --base-url https://.../download/v0.1.0/
 *   --key 私钥文件（或环境变量 WUSIM_UPDATE_KEY 放私钥内容）
 *   --component app=0.1.0=文件.zip  可写多次，也可以是 runtime=21.0.9=... shell=0.1.0=...
 *   --installer 安装包文件（可选）
 *   --notes-zh 说明 --notes-en notes --out latest.json
 *   已经有 latest.json 时会合并（多个平台分几次生成）
 * </pre>
 */
public final class UpdateTool {

    private UpdateTool() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.out.println("用法：update-tool keygen 私钥文件 | update-tool manifest 选项...");
            return;
        }
        switch (args[0]) {
            case "keygen" -> keygen(Path.of(args[1]));
            case "manifest" -> manifest(args);
            default -> throw new IllegalArgumentException("未知命令：" + args[0]);
        }
    }

    private static void keygen(Path out) throws Exception {
        if (Files.exists(out)) {
            throw new IllegalStateException(out + " 已经存在，不覆盖");
        }
        KeyPair kp = UpdateSignature.generate();
        Files.writeString(out, Base64.getEncoder().encodeToString(kp.getPrivate().getEncoded()) + "\n", StandardCharsets.US_ASCII);
        System.out.println(Base64.getEncoder().encodeToString(kp.getPublic().getEncoded()));
    }

    private static void manifest(String[] args) throws Exception {
        String version = null, platform = null, baseUrl = null, keyFile = null, installer = null, out = "latest.json";
        String notesZh = "", notesEn = "";
        java.util.List<String[]> components = new java.util.ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--version" -> version = args[++i];
                case "--platform" -> platform = args[++i];
                case "--base-url" -> baseUrl = args[++i];
                case "--key" -> keyFile = args[++i];
                case "--component" -> components.add(args[++i].split("=", 3));
                case "--installer" -> installer = args[++i];
                case "--notes-zh" -> notesZh = args[++i];
                case "--notes-en" -> notesEn = args[++i];
                case "--out" -> out = args[++i];
                default -> throw new IllegalArgumentException("未知选项：" + args[i]);
            }
        }
        String keyText = keyFile != null ? Files.readString(Path.of(keyFile)) : System.getenv("WUSIM_UPDATE_KEY");
        if (keyText == null || keyText.isBlank()) {
            throw new IllegalStateException("没有私钥：用 --key 指定文件，或设置环境变量 WUSIM_UPDATE_KEY");
        }
        PrivateKey key = UpdateSignature.privateKey(keyText);
        if (!baseUrl.endsWith("/")) {
            baseUrl += "/";
        }

        Path outPath = Path.of(out);
        ObjectNode root = Files.exists(outPath) ? (ObjectNode) Core.JSON.readTree(outPath.toFile()) : Core.JSON.createObjectNode();
        root.put("version", version);
        root.put("date", LocalDate.now().toString());
        ObjectNode notes = root.putObject("notes");
        notes.put("zh-CN", notesZh);
        notes.put("en", notesEn);
        ObjectNode plat = root.with("platforms").putObject(platform);

        ArrayNode comps = plat.putObject("portable").putArray("components");
        for (String[] c : components) {
            Path f = Path.of(c[2]);
            String sha = UpdateSignature.sha256(f);
            ObjectNode n = comps.addObject();
            n.put("name", c[0]);
            n.put("version", c[1]);
            n.put("url", baseUrl + f.getFileName());
            n.put("size", Files.size(f));
            n.put("sha256", sha);
            n.put("sig", UpdateSignature.sign(key, c[0], c[1], sha));
        }
        if (installer != null) {
            Path f = Path.of(installer);
            String sha = UpdateSignature.sha256(f);
            ObjectNode n = plat.putObject("installer");
            n.put("url", baseUrl + f.getFileName());
            n.put("size", Files.size(f));
            n.put("sha256", sha);
            n.put("sig", UpdateSignature.sign(key, "installer", version, sha));
        }
        Files.writeString(outPath, Core.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root));
        System.out.println("已生成 " + outPath.toAbsolutePath());
    }
}
