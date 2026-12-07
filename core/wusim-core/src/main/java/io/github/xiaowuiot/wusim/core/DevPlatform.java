package io.github.xiaowuiot.wusim.core;

import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

/**
 * 简易 808 平台：{@code java -jar wusim-core.jar platform --port 7808}。
 * <p>
 * 用协议库自带的服务端，终端注册即通过（内存里发鉴权码），收到的每条消息打一行。本机联调和冒烟测试用，不是正式的平台。
 */
public final class DevPlatform {

    private DevPlatform() {
    }

    public static void main(String[] args) throws Exception {
        int port = 7808;
        String bind = "127.0.0.1";
        boolean quiet = false;
        int gbPort = 0;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--bind" -> bind = args[++i];
                case "--quiet" -> quiet = true;
                case "--gb-port" -> gbPort = Integer.parseInt(args[++i]);
                case "--help", "-h" -> {
                    System.out.println("用法：wusim-core platform [--port 7808] [--gb-port 7814] [--bind 127.0.0.1] [--quiet]");
                    return;
                }
                default -> throw new IllegalArgumentException("未知参数：" + args[i]);
            }
        }
        DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
        boolean q = quiet;
        Jt808Server server = Jt808Server.builder().port(port).bindAddress(bind).authService(new InMemoryAuthService())
                .listener((session, msg) -> {
                    if (!q) {
                        System.out.printf("%s %s 0x%04X %s%n", LocalTime.now().format(tf), session.getDeviceId(), msg.getMsgId(),
                                msg.getBody() == null ? "" : msg.getBody());
                    }
                    return CompletableFuture.completedFuture(null);
                }).build();
        server.start();
        System.out.println("808 平台已启动：" + bind + ":" + port + "（终端注册即通过），按 Ctrl+C 停止");
        io.github.xiaowuiot.protocol.gb32960.server.Gb32960Server gb = null;
        if (gbPort > 0) {
            gb = io.github.xiaowuiot.protocol.gb32960.server.Gb32960Server.builder().port(gbPort).bindAddress(bind).build();
            gb.start();
            System.out.println("32960 平台已启动：" + bind + ":" + gbPort);
        }
        io.github.xiaowuiot.protocol.gb32960.server.Gb32960Server gbServer = gb;
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            if (gbServer != null) {
                gbServer.stop();
            }
            done.countDown();
        }));
        done.await();
    }
}
