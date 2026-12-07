package io.github.xiaowuiot.wusim.engine.gb28181;

import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceInfo;
import io.github.xiaowuiot.protocol.gb28181.manscdp.DeviceStatus;
import io.github.xiaowuiot.protocol.gb28181.manscdp.MobilePosition;
import io.github.xiaowuiot.protocol.gb28181.manscdp.PtzCmd;
import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.server.Credential;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181Listener;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181SipServer;
import io.github.xiaowuiot.protocol.gb28181.server.InviteRequest;
import io.github.xiaowuiot.protocol.gb28181.server.InviteSession;
import io.github.xiaowuiot.protocol.gb28181.server.SipDevice;
import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.wusim.engine.Fleet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 用协议库的平台端 SIP 服务当对端，跑一遍国标设备的全流程
 */
class GbDeviceTest {

    static final String DEVICE = "34020000001320000001";
    static final String PLATFORM = "34020000002000000001";
    static final String PASSWORD = "12345678";

    @TempDir
    Path dir;

    final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    final List<String> statuses = new CopyOnWriteArrayList<>();
    Gb28181SipServer server;
    Fleet fleet;

    @BeforeEach
    void start() throws Exception {
        server = Gb28181SipServer.builder()
                .serverId(PLATFORM)
                .host("127.0.0.1")
                .bindAddress("127.0.0.1")
                .port(0)
                .authenticator((id, req, remote) -> CompletableFuture.completedFuture(Credential.password(PASSWORD, null)))
                .listener(new Gb28181Listener() {
                    @Override
                    public void onRegistered(SipDevice device, boolean first) {
                        events.add("registered " + device.transport());
                    }

                    @Override
                    public void onUnregistered(SipDevice device, String reason) {
                        events.add("offline");
                    }

                    @Override
                    public void onMobilePosition(SipDevice device, MobilePosition position) {
                        events.add("position " + position.longitude);
                    }
                })
                .build();
        server.start();
        fleet = new Fleet(dir, new EngineListener() {
            @Override
            public void status(String phone, Status status, String detail) {
                statuses.add(status + (detail == null ? "" : " " + detail));
            }
        });
    }

    @AfterEach
    void stop() {
        fleet.close();
        server.stop();
    }

    private GbConfig config(boolean tcp, Set<GbFault> faults, String password) {
        List<GbConfig.Channel> channels = List.of(
                new GbConfig.Channel(GbConfig.channelId(DEVICE, 0), "前门", 1, true),
                new GbConfig.Channel(GbConfig.channelId(DEVICE, 1), "后门", 3, true));
        return new GbConfig(1, DEVICE, "测试设备", channels, "127.0.0.1", server.getPort(), PLATFORM, "3402000000",
                password, tcp, Duration.ofSeconds(3600), Duration.ofSeconds(60), 3, null, "2016", null, null, 1, "GB2312",
                "127.0.0.1", null, false, faults);
    }

    private String await(String prefix) throws InterruptedException {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            String e = events.poll(200, TimeUnit.MILLISECONDS);
            if (e != null && e.startsWith(prefix)) {
                return e;
            }
        }
        fail("等不到事件 " + prefix + "，状态：" + statuses);
        return null;
    }

    private static void waitFor(BooleanSupplier cond, String what) throws InterruptedException {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        fail("等不到：" + what);
    }

    @SuppressWarnings("unchecked")
    private String notes() {
        GbDevice d = fleet.gb(DEVICE).orElseThrow();
        return String.valueOf(((List<Map<String, Object>>) d.view().get("notes")).stream().map(m -> m.get("text")).toList());
    }

    @Test
    void udpFullFlow() throws Exception {
        fleet.onlineGb(config(false, Set.of(), PASSWORD), Duration.ZERO, null).get(5, TimeUnit.SECONDS);
        assertEquals("registered UDP", await("registered"));
        waitFor(() -> statuses.stream().anyMatch(s -> s.startsWith("ONLINE")), "设备报在线");

        Catalog catalog = server.queryCatalog(DEVICE).get(8, TimeUnit.SECONDS);
        assertEquals(2, catalog.sumNum);
        assertEquals(2, catalog.items.size());
        assertEquals("前门", catalog.items.get(0).name);

        DeviceInfo info = server.queryDeviceInfo(DEVICE).get(5, TimeUnit.SECONDS);
        assertEquals("Wusim", info.manufacturer);
        DeviceStatus st = server.queryDeviceStatus(DEVICE).get(5, TimeUnit.SECONDS);
        assertNotNull(st);

        server.subscribeMobilePosition(DEVICE, 1, 60).get(5, TimeUnit.SECONDS);
        assertTrue(await("position").length() > 9);

        String channel = GbConfig.channelId(DEVICE, 0);
        server.ptz(DEVICE, channel, PtzCmd.move(-1, 1, 0, 128, 0)).get(5, TimeUnit.SECONDS);
        waitFor(() -> notes().contains("云台"), "云台指令写进日志");
        assertTrue(notes().contains("左上"), notes());

        try (DatagramSocket rtp = new DatagramSocket(0)) {
            rtp.setSoTimeout(5000);
            InviteSession s = server.invite(DEVICE, channel,
                    new InviteRequest("127.0.0.1", rtp.getLocalPort(), "0100000001", MediaTransport.UDP)).get(8, TimeUnit.SECONDS);
            byte[] buf = new byte[2048];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            rtp.receive(p);
            assertEquals(0x80, buf[0] & 0xC0);
            assertEquals(96, buf[1] & 0x7F);
            assertEquals(100000001, (buf[8] & 0xFF) << 24 | (buf[9] & 0xFF) << 16 | (buf[10] & 0xFF) << 8 | (buf[11] & 0xFF));
            // 第一个包是关键帧的开头：PS 包头 + 系统头
            boolean sawPack = false;
            for (int i = 0; i < 10 && !sawPack; i++) {
                sawPack = buf[12] == 0 && buf[13] == 0 && buf[14] == 1 && (buf[15] & 0xFF) == 0xBA;
                if (!sawPack) {
                    rtp.receive(p);
                }
            }
            assertTrue(sawPack, "RTP 负载应以 PS 包头开始");
            GbDevice d = fleet.gb(DEVICE).orElseThrow();
            waitFor(() -> ((List<?>) d.view().get("streams")).size() == 1, "推流状态");
            server.bye(s.callId()).get(5, TimeUnit.SECONDS);
            waitFor(() -> ((List<?>) d.view().get("streams")).isEmpty(), "挂断后停止推流");
        }

        fleet.offline(DEVICE).get(8, TimeUnit.SECONDS);
        assertEquals("offline", await("offline"));
    }

    @Test
    void tcpSignalingAndTcpStream() throws Exception {
        fleet.onlineGb(config(true, Set.of(), PASSWORD), Duration.ZERO, null).get(5, TimeUnit.SECONDS);
        assertEquals("registered TCP", await("registered"));
        String channel = GbConfig.channelId(DEVICE, 0);
        try (ServerSocket media = new ServerSocket(0)) {
            media.setSoTimeout(8000);
            server.invite(DEVICE, channel, new InviteRequest("127.0.0.1", media.getLocalPort(), "0100000002",
                    MediaTransport.TCP_PASSIVE)).get(8, TimeUnit.SECONDS);
            try (Socket s = media.accept()) {
                s.setSoTimeout(5000);
                DataInputStream in = new DataInputStream(s.getInputStream());
                int len = in.readUnsignedShort();
                byte[] pkt = new byte[len];
                in.readFully(pkt);
                assertEquals(96, pkt[1] & 0x7F);
                ByteArrayOutputStream ps = new ByteArrayOutputStream();
                ps.write(pkt, 12, len - 12);
                assertEquals(0xBA, ps.toByteArray()[3] & 0xFF);
            }
        }
    }

    @Test
    void wrongPasswordIsReported() throws Exception {
        fleet.onlineGb(config(false, Set.of(GbFault.WRONG_PASSWORD), PASSWORD), Duration.ZERO, null).get(5, TimeUnit.SECONDS);
        waitFor(() -> statuses.stream().anyMatch(s -> s.startsWith("OFFLINE")), "密码错时报离线");
        assertTrue(server.device(DEVICE) == null);
    }

    @Test
    void catalogDropSendsOnePacketLess() throws Exception {
        fleet.onlineGb(config(false, Set.of(GbFault.CATALOG_DROP), PASSWORD), Duration.ZERO, null).get(5, TimeUnit.SECONDS);
        await("registered");
        server.queryCatalog(DEVICE).handle((c, e) -> null);
        waitFor(() -> notes().contains("少发 1 包"), "目录少发一包");
    }
}
