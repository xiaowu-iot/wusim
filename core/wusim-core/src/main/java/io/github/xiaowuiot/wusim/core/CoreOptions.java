package io.github.xiaowuiot.wusim.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * 内核启动参数。外壳（Tauri / 浏览器模式启动器）按自己的情况传，单独运行 jar 时都有默认值。
 *
 * <pre>
 * --listen 127.0.0.1:0      监听地址，端口 0 表示随机
 * --token xxx               接口令牌，不传就随机生成
 * --base-dir 目录            程序根目录（current.json、app/、runtime/ 所在），免安装版自动更新要用
 * --data-dir 目录            用户数据目录
 * --web-dir 目录             前端文件目录，默认 jar 旁边的 web/
 * --edition portable|installer|appimage|dev
 * --shell tauri|browser|none 谁在显示界面
 * --open-browser            就绪后用系统浏览器打开界面（没有 WebView2 时的兜底）
 * --update-url URL           latest.json 地址
 * --self-test               把主要接口走一遍后退出，打包时检查精简 JRE 缺不缺模块
 * </pre>
 */
public final class CoreOptions {

    public static final String DEFAULT_UPDATE_URL = "https://github.com/xiaowu-iot/wusim/releases/latest/download/latest.json";

    public String host = "127.0.0.1";
    public int port = 0;
    public String token;
    public Path baseDir;
    public Path dataDir;
    public Path webDir;
    public String edition = "dev";
    public String shell = "none";
    public boolean openBrowser;
    public String updateUrl = DEFAULT_UPDATE_URL;
    public boolean selfTest;

    public static CoreOptions parse(String[] args) {
        CoreOptions o = new CoreOptions();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--listen" -> {
                    String v = args[++i];
                    int c = v.lastIndexOf(':');
                    o.host = v.substring(0, c);
                    o.port = Integer.parseInt(v.substring(c + 1));
                }
                case "--token" -> o.token = args[++i];
                case "--base-dir" -> o.baseDir = Path.of(args[++i]).toAbsolutePath().normalize();
                case "--data-dir" -> o.dataDir = Path.of(args[++i]).toAbsolutePath().normalize();
                case "--web-dir" -> o.webDir = Path.of(args[++i]).toAbsolutePath().normalize();
                case "--edition" -> o.edition = args[++i];
                case "--shell" -> o.shell = args[++i];
                case "--open-browser" -> o.openBrowser = true;
                case "--update-url" -> o.updateUrl = args[++i];
                case "--self-test" -> o.selfTest = true;
                default -> throw new IllegalArgumentException("未知参数：" + a);
            }
        }
        if (o.token == null || o.token.isBlank()) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            o.token = HexFormat.of().formatHex(b);
        }
        Path jarDir = jarDir();
        if (o.webDir == null) {
            o.webDir = jarDir.resolve("web");
        }
        if (o.dataDir == null) {
            o.dataDir = jarDir.resolve("data");
        }
        try {
            Files.createDirectories(o.dataDir.resolve("logs"));
        } catch (Exception e) {
            // 目录建不了也照样启动，只是没有日志文件
        }
        return o;
    }

    /** 本机访问（只能通过 Host 是 127.0.0.1 / localhost 的请求访问） */
    public boolean loopbackOnly() {
        return "127.0.0.1".equals(host) || "localhost".equals(host);
    }

    static Path jarDir() {
        try {
            Path p = Path.of(WusimCore.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isRegularFile(p) ? p.getParent() : p;
        } catch (Exception e) {
            return Path.of(".").toAbsolutePath().normalize();
        }
    }
}
