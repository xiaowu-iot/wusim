package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies;
import io.github.xiaowuiot.protocol.adas.AttachmentServer;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;
import io.github.xiaowuiot.protocol.jt1078.media.MediaServer;
import io.github.xiaowuiot.protocol.jt1078.media.StreamHub;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationBatch;
import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.config.VersionMode;
import io.github.xiaowuiot.wusim.engine.fault.FaultTiming;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 端到端：协议库自带的 808 服务端（内存鉴权）+ 模拟器，走真实的 TCP。
 */
class SimulatorIntegrationTest {

    @TempDir
    Path dir;

    /**
     * 5 台车（2019 / 2013 / 2011 混合）跑 10 秒：都注册、鉴权成功、位置源源不断；
     * 2 号车开了补传场景（节奏压缩 100 倍：在线 6 秒、断网 0.6 秒），断网恢复后应该收到 0x0704 盲区补报
     */
    @Test
    @Timeout(60)
    void fiveVehiclesRegisterAuthenticateAndReport() throws Exception {
        int port = freePort();
        InMemoryAuthService auth = new InMemoryAuthService();
        Map<String, AtomicInteger> locations = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> blindBatches = new ConcurrentHashMap<>();
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(auth)
                .listener((session, msg) -> {
                    if (msg.getMsgId() == MessageId.LOCATION) {
                        locations.computeIfAbsent(session.getDeviceId(), k -> new AtomicInteger()).incrementAndGet();
                    } else if (msg.getMsgId() == MessageId.LOCATION_BATCH && msg.<LocationBatch>getBody().isBlindArea()) {
                        blindBatches.computeIfAbsent(session.getDeviceId(), k -> new AtomicInteger()).incrementAndGet();
                    }
                    return CompletableFuture.completedFuture(null);
                }).build();
        server.start();
        SimulatorOptions options = SimulatorOptions.builder()
                .server(new ServerAddress("127.0.0.1", port)).count(5).versionMode(VersionMode.MIXED)
                .reportInterval(Duration.ofMillis(200)).heartbeatInterval(Duration.ofSeconds(2))
                .fault("backfill=2").faultTiming(FaultTiming.defaults().scaled(1 / 100.0))
                .activeSafety(false).video(false).dataDir(dir).rampPerSecond(50).build();
        Simulator simulator = new Simulator(options);
        try {
            simulator.start();
            Thread.sleep(10_000);

            for (int no = 1; no <= 5; no++) {
                String phone = options.phoneOf(no);
                assertThat(auth.registerInfo(phone)).as("%d 号车注册", no).isNotNull();
                assertThat(locations.get(phone)).as("%d 号车鉴权后上报位置", no).isNotNull();
                assertThat(locations.get(phone).get()).as("%d 号车位置条数", no).isGreaterThan(3);
            }
            // 1 号车没有故障场景，一直在线
            assertThat(server.getSessions().get(options.phoneOf(1))).isNotNull();
            assertThat(blindBatches.get(options.phoneOf(2))).as("补传场景的 0x0704").isNotNull();
            assertThat(simulator.stats().registered.sum()).isEqualTo(5);
            assertThat(simulator.terminals().get(1).backfilled()).isPositive();
        } finally {
            simulator.close();
            server.stop();
        }
        // 鉴权码落盘，下次启动直接鉴权
        List<String> saved = Files.readAllLines(dir.resolve("auth-codes.properties"));
        assertThat(saved.stream().filter(s -> s.startsWith("138"))).hasSize(5);
        // 车辆状态落盘，下次启动从停下的地方接着开
        List<String> states = Files.readAllLines(dir.resolve("vehicle-state.properties"));
        assertThat(states.stream().filter(s -> s.startsWith("138"))).hasSize(5);
    }

    /**
     * 主动安全：车上报带 0x64 / 0x65 的位置，平台下发 0x9208，模拟器连附件服务器把三张图传上去
     */
    @Test
    @Timeout(60)
    void activeSafetyAttachmentsReachTheAttachmentServer() throws Exception {
        int port = freePort();
        int attachmentPort = freePort();
        List<byte[]> files = new CopyOnWriteArrayList<>();
        AttachmentServer attachments = new AttachmentServer(attachmentPort, (info, file, data) -> files.add(data));
        AtomicReference<Jt808Server> ref = new AtomicReference<>();
        AtomicBoolean requested = new AtomicBoolean();
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(new InMemoryAuthService())
                .listener((session, msg) -> {
                    SafetyAlarm alarm = safetyAlarm(msg);
                    if (alarm != null && requested.compareAndSet(false, true)) {
                        ref.get().getCommandSender().send(session.getDeviceId(), ActiveSafetyExtension.UPLOAD_COMMAND,
                                new AttachmentBodies.UploadCommand("127.0.0.1", attachmentPort, 0, alarm.getMark(),
                                        "0123456789abcdef0123456789abcdef"), 5, TimeUnit.SECONDS);
                    }
                    return CompletableFuture.completedFuture(null);
                }).build();
        ref.set(server);
        server.start();
        attachments.start();
        SimulatorOptions options = SimulatorOptions.builder()
                .server(new ServerAddress("127.0.0.1", port)).count(1).noFaults(true)
                .reportInterval(Duration.ofMillis(300)).safetyInterval(Duration.ofSeconds(1))
                .video(false).dataDir(dir).build();
        Simulator simulator = new Simulator(options);
        try {
            simulator.start();
            long until = System.currentTimeMillis() + 45_000;
            while (files.size() < 3 && System.currentTimeMillis() < until) {
                Thread.sleep(200);
            }
            assertThat(files).hasSize(3).allSatisfy(f -> assertThat(f).startsWith((byte) 0xFF, (byte) 0xD8));
        } finally {
            simulator.close();
            attachments.stop();
            server.stop();
        }
    }

    /**
     * 1078：0x9101 后模拟器连媒体服务器推 H.264，协议库的媒体服务能组出完整的帧；0x9205 回录像列表；0x9102 关闭后停止推流
     */
    @Test
    @Timeout(60)
    void videoIsPushedToTheMediaServer() throws Exception {
        int port = freePort();
        int livePort = freePort();
        StreamHub hub = new StreamHub(5, 5);
        // 媒体服务默认只收平台请求过的流；测试里平台就是这里，直接放行
        hub.setAuthorizer(new StreamHub.Authorizer() {
            @Override
            public boolean allowPublish(String key) {
                return true;
            }

            @Override
            public boolean allowPlay(String key, String token) {
                return true;
            }
        });
        MediaServer media = new MediaServer(hub, "127.0.0.1", livePort, 0, freePort(), 0);
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(new InMemoryAuthService()).build();
        server.start();
        media.start();
        SimulatorOptions options = SimulatorOptions.builder()
                .server(new ServerAddress("127.0.0.1", port)).count(1).noFaults(true).activeSafety(false)
                .reportInterval(Duration.ofSeconds(1)).dataDir(dir).build();
        Simulator simulator = new Simulator(options);
        try {
            simulator.start();
            String device = options.phoneOf(1);
            waitUntil(() -> server.getSessions().get(device) != null);

            Jt808Message list = server.getCommandSender().send(device, Jt1078Bodies.RESOURCE_QUERY,
                    new Jt1078Bodies.ResourceQuery(0, null, null, 0, 0, 0, 0), 5, TimeUnit.SECONDS).get();
            assertThat(list.getMsgId()).isEqualTo(Jt1078Bodies.RESOURCE_LIST);

            Jt808Message ack = server.getCommandSender().send(device, Jt1078Bodies.REALTIME_REQUEST,
                    new Jt1078Bodies.RealtimeRequest("127.0.0.1", livePort, 0, 1, Jt1078Bodies.DATA_VIDEO, 0), 5, TimeUnit.SECONDS).get();
            assertThat(ack.<GeneralResponse>getBody().isSuccess()).isTrue();
            String key = device + "_1";
            waitUntil(() -> hub.get(key) != null && hub.get(key).frames() >= 10);
            assertThat(hub.get(key).payload()).isEqualTo("H.264");
            assertThat(simulator.stats().streams.get()).isEqualTo(1);

            server.getCommandSender().send(device, Jt1078Bodies.REALTIME_CONTROL,
                    new Jt1078Bodies.RealtimeControl(1, Jt1078Bodies.RealtimeControl.CLOSE, 0, 0), 5, TimeUnit.SECONDS).get();
            waitUntil(() -> simulator.stats().streams.get() == 0);
        } finally {
            simulator.close();
            media.stop();
            server.stop();
        }
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long until = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("20 秒内条件没有满足");
            }
            Thread.sleep(100);
        }
    }

    private static SafetyAlarm safetyAlarm(Jt808Message msg) {
        if (msg.getMsgId() != MessageId.LOCATION) {
            return null;
        }
        Map<Integer, Object> extras = msg.<Location>getBody().getExtras();
        Object a = extras.getOrDefault(ActiveSafetyExtension.EXTRA_ADAS, extras.get(ActiveSafetyExtension.EXTRA_DSM));
        return a instanceof SafetyAlarm s ? s : null;
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }
}
