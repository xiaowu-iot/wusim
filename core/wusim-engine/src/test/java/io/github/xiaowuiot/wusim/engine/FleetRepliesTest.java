package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.protocol.gb32960.server.Gb32960Server;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.jt808.ReplyPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 应答规则（回失败、不回、延迟、自定义、断开）对在跑的终端马上生效；故障场景按设备开；32960 车辆接进 Fleet
 */
class FleetRepliesTest {

    @TempDir
    Path dir;

    @Test
    @Timeout(90)
    void replyRulesApplyLive() throws Exception {
        int port = freePort();
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(new InMemoryAuthService())
                .listener((s, m) -> CompletableFuture.completedFuture(null)).build();
        server.start();
        List<String> statuses = new CopyOnWriteArrayList<>();
        Map<Integer, ReplyPolicy.Reply> rules = new ConcurrentHashMap<>();
        try (Fleet fleet = new Fleet(dir, new EngineListener() {
            @Override
            public void status(String phone, Status status, String detail) {
                statuses.add(status.name());
            }
        })) {
            fleet.replies((phone, id) -> rules.getOrDefault(id, ReplyPolicy.Reply.NORMAL));
            fleet.online(new Fleet.Device(1, "13800000001", "粤BA0001", Jt808Version.V2013, new ServerAddress("127.0.0.1", port),
                    Duration.ofSeconds(30), Duration.ofSeconds(30), false, false, Set.of()), Duration.ZERO);
            waitFor(() -> statuses.contains("ONLINE"));
            var sender = server.getCommandSender();

            // 默认：位置查询回 0x0201
            Jt808Message m = sender.send("13800000001", MessageId.LOCATION_QUERY, null, 5, TimeUnit.SECONDS).get();
            assertThat(m.getMsgId()).isEqualTo(MessageId.LOCATION_QUERY_RESPONSE);

            // 回失败
            rules.put(MessageId.QUERY_PARAMS, ReplyPolicy.Reply.result(GeneralResponse.FAILURE));
            m = sender.send("13800000001", MessageId.QUERY_PARAMS, null, 5, TimeUnit.SECONDS).get();
            assertThat(m.getMsgId()).isEqualTo(MessageId.TERMINAL_GENERAL_RESPONSE);
            assertThat(m.<GeneralResponse>getBody().getResult()).isEqualTo(GeneralResponse.FAILURE);

            // 自定义：自己拼一个 0x0001，结果 3
            rules.put(MessageId.QUERY_PARAMS, ReplyPolicy.Reply.custom(0x0001, "{replySerial} {replyId} 03"));
            m = sender.send("13800000001", MessageId.QUERY_PARAMS, null, 5, TimeUnit.SECONDS).get();
            assertThat(m.<GeneralResponse>getBody().getResult()).isEqualTo(GeneralResponse.UNSUPPORTED);

            // 延迟 1.5 秒
            rules.put(MessageId.LOCATION_QUERY, ReplyPolicy.Reply.delay(1500));
            long t0 = System.currentTimeMillis();
            m = sender.send("13800000001", MessageId.LOCATION_QUERY, null, 10, TimeUnit.SECONDS).get();
            assertThat(m.getMsgId()).isEqualTo(MessageId.LOCATION_QUERY_RESPONSE);
            assertThat(System.currentTimeMillis() - t0).isGreaterThanOrEqualTo(1400);

            // 不回：超时
            rules.put(MessageId.LOCATION_QUERY, ReplyPolicy.Reply.ignore());
            assertThatThrownBy(() -> sender.send("13800000001", MessageId.LOCATION_QUERY, null, 1, TimeUnit.SECONDS).get())
                    .hasCauseInstanceOf(java.util.concurrent.TimeoutException.class);

            // 断开：掉线后自动重连
            rules.put(MessageId.LINK_CHECK, ReplyPolicy.Reply.disconnect());
            statuses.clear();
            sender.sendOnly("13800000001", MessageId.LINK_CHECK, null);
            waitFor(() -> statuses.contains("OFFLINE") && statuses.contains("ONLINE"));
        } finally {
            server.stop();
        }
    }

    @Test
    @Timeout(60)
    void faultsAndGbVehicles() throws Exception {
        int port = freePort();
        int gbPort = freePort();
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(new InMemoryAuthService())
                .listener((s, m) -> CompletableFuture.completedFuture(null)).build();
        Gb32960Server gb = Gb32960Server.builder().port(gbPort).bindAddress("127.0.0.1").build();
        server.start();
        gb.start();
        Map<String, List<String>> statuses = new ConcurrentHashMap<>();
        List<String> gbFrames = new CopyOnWriteArrayList<>();
        try (Fleet fleet = new Fleet(dir, new EngineListener() {
            @Override
            public void status(String phone, Status status, String detail) {
                statuses.computeIfAbsent(phone, k -> new CopyOnWriteArrayList<>()).add(status.name());
            }

            @Override
            public void frame(String phone, Direction direction, byte[] wire) {
                if (phone.startsWith("LWS")) {
                    gbFrames.add(direction + " " + String.format("%02X", wire[2]));
                }
            }
        })) {
            // 鉴权失败场景：节奏压缩到百分之一，先报 OFFLINE（鉴权失败）
            fleet.online(new Fleet.Device(1, "13800000009", "粤BA0009", Jt808Version.V2019, new ServerAddress("127.0.0.1", port),
                    Duration.ofSeconds(30), Duration.ofSeconds(30), false, false, Set.of(Fault.AUTH_FAIL), 0.01, Fleet.Device.JT808),
                    Duration.ZERO);
            String vin = "LWSIM000000000001";
            fleet.online(new Fleet.Device(2, vin, "粤BD00001", null, new ServerAddress("127.0.0.1", gbPort),
                    Duration.ofSeconds(1), Duration.ofSeconds(30), false, false, Set.of(), 1, Fleet.Device.GB32960), Duration.ZERO);
            waitFor(() -> statuses.getOrDefault(vin, List.of()).contains("ONLINE"));
            assertThat(statuses.get(vin)).containsSubsequence("CONNECTING", "AUTHENTICATING", "ONLINE");
            // 登入 0x01、平台应答、实时数据 0x02
            waitFor(() -> gbFrames.contains("UP 01") && gbFrames.contains("DOWN 01") && gbFrames.contains("UP 02"));
            assertThat(fleet.ev(vin)).isPresent();
            assertThat(fleet.running(vin)).isTrue();
            waitFor(() -> statuses.getOrDefault("13800000009", List.of()).contains("OFFLINE"));

            fleet.offline(vin).get();
            assertThat(statuses.get(vin)).contains("STOPPED");
            assertThat(fleet.running(vin)).isFalse();
            assertThatThrownBy(() -> fleet.online(new Fleet.Device(3, "bad", "x", null, new ServerAddress("127.0.0.1", gbPort),
                    Duration.ofSeconds(1), Duration.ofSeconds(30), false, false, Set.of(), 1, Fleet.Device.GB32960), Duration.ZERO))
                    .hasMessageContaining("VIN");
        } finally {
            server.stop();
            gb.stop();
        }
    }

    private static int freePort() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static void waitFor(BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + 30_000;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("等待超时");
            }
            Thread.sleep(50);
        }
    }
}
