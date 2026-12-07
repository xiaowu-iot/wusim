package io.github.xiaowuiot.wusim.core;

import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;
import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.server.Credential;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181Listener;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181SipServer;
import io.github.xiaowuiot.protocol.gb28181.server.InviteRequest;
import io.github.xiaowuiot.protocol.gb28181.server.SipDevice;
import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;

import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.time.LocalTime;
import java.util.concurrent.atomic.AtomicLong;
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
        int sipPort = 0;
        boolean sipInvite = false;
        String sipMedia = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--bind" -> bind = args[++i];
                case "--quiet" -> quiet = true;
                case "--gb-port" -> gbPort = Integer.parseInt(args[++i]);
                case "--sip-port" -> sipPort = Integer.parseInt(args[++i]);
                case "--sip-invite" -> sipInvite = true;
                case "--sip-media" -> sipMedia = args[++i];
                case "--help", "-h" -> {
                    System.out.println("用法：wusim-core platform [--port 7808] [--gb-port 7814] [--sip-port 5060 [--sip-invite]] [--bind 127.0.0.1] [--quiet]");
                    System.out.println("  --sip-port    起一个 GB/T 28181 平台（平台编码 34020000002000000001，密码 12345678）");
                    System.out.println("  --sip-invite  设备注册后自动点播第一个通道，收到的 RTP 包数每 5 秒打一行");
                    System.out.println("  --sip-media   点播时让设备把流推到这个地址（host:port），比如 ZLMediaKit 的收流端口");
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
        Gb28181SipServer sip = sipPort > 0 ? startSip(bind, sipPort, sipInvite || sipMedia != null, sipMedia, q, tf) : null;
        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            if (gbServer != null) {
                gbServer.stop();
            }
            if (sip != null) {
                sip.stop();
            }
            done.countDown();
        }));
        done.await();
    }

    /**
     * 简易国标平台：注册即通过（密码 12345678），注册后查目录、订阅移动位置（5 秒），可选自动点播第一个通道
     */
    private static Gb28181SipServer startSip(String bind, int port, boolean invite, String media, boolean quiet, DateTimeFormatter tf)
            throws InterruptedException {
        AtomicLong rtp = new AtomicLong();
        DatagramSocket sink;
        try {
            sink = invite && media == null ? new DatagramSocket(new InetSocketAddress(bind, 0)) : null;
        } catch (java.net.SocketException e) {
            throw new IllegalStateException("占收流端口失败：" + e.getMessage(), e);
        }
        Gb28181SipServer[] holder = new Gb28181SipServer[1];
        Gb28181SipServer s = Gb28181SipServer.builder().serverId("34020000002000000001").host(bind).bindAddress(bind).port(port)
                .authenticator((id, req, remote) -> CompletableFuture.completedFuture(Credential.password("12345678", null)))
                .listener(new Gb28181Listener() {
                    @Override
                    public void onRegistered(SipDevice device, boolean first) {
                        System.out.printf("%s 国标设备 %s 已注册（%s，%s）%n", LocalTime.now().format(tf), device.deviceId(),
                                device.transport(), device.version());
                        if (!first) {
                            return;
                        }
                        Gb28181SipServer p = holder[0];
                        p.queryCatalog(device.deviceId()).thenAccept(c -> {
                            System.out.printf("%s 国标设备 %s 目录 %d 个通道%n", LocalTime.now().format(tf), device.deviceId(), c.items.size());
                            p.subscribeMobilePosition(device.deviceId(), 5, 3600);
                            if (invite && !c.items.isEmpty()) {
                                String mediaHost = media != null ? media.substring(0, media.lastIndexOf(':')) : bind;
                                int mediaPort = media != null ? Integer.parseInt(media.substring(media.lastIndexOf(':') + 1)) : sink.getLocalPort();
                                p.invite(device.deviceId(), c.items.get(0).deviceId, new InviteRequest(mediaHost, mediaPort,
                                        "0" + device.deviceId().substring(3, 8) + "0001", MediaTransport.UDP))
                                        .thenAccept(x -> System.out.printf("%s 点播 %s 成功，收流端口 %d%n", LocalTime.now().format(tf),
                                                x.channelId(), mediaPort));
                            }
                        });
                    }

                    @Override
                    public void onUnregistered(SipDevice device, String reason) {
                        System.out.printf("%s 国标设备 %s 离线：%s%n", LocalTime.now().format(tf), device.deviceId(), reason);
                    }

                    @Override
                    public void onMobilePosition(SipDevice device, MobilePosition position) {
                        if (!quiet) {
                            System.out.printf("%s 国标设备 %s 位置 %s, %s%n", LocalTime.now().format(tf), device.deviceId(),
                                    position.longitude, position.latitude);
                        }
                    }
                })
                .build();
        holder[0] = s;
        s.start();
        System.out.println("GB/T 28181 平台已启动：" + bind + ":" + port + "（UDP / TCP，平台编码 34020000002000000001，密码 12345678）");
        if (sink != null) {
            Thread.ofVirtual().name("gb-sink").start(() -> {
                byte[] buf = new byte[2048];
                java.net.DatagramPacket p = new java.net.DatagramPacket(buf, buf.length);
                while (!sink.isClosed()) {
                    try {
                        sink.receive(p);
                        rtp.incrementAndGet();
                    } catch (java.io.IOException e) {
                        return;
                    }
                }
            });
            Thread.ofVirtual().name("gb-sink-report").start(() -> {
                long last = 0;
                while (true) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long n = rtp.get();
                    if (n != last) {
                        System.out.printf("%s 收到 RTP 包 %d 个%n", LocalTime.now().format(tf), n);
                        last = n;
                    }
                }
            });
        }
        return s;
    }
}
