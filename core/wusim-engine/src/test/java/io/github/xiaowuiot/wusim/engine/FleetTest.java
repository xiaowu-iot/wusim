package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fleet：运行时一台一台上线、下线、重新上线，状态和收发报文都报给 listener，能从指定终端原样发报文
 */
class FleetTest {

    @TempDir
    Path dir;

    @Test
    @Timeout(60)
    void onlineOfflineAndRawSend() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        Jt808Server server = Jt808Server.builder().port(port).bindAddress("127.0.0.1").authService(new InMemoryAuthService())
                .listener((session, msg) -> CompletableFuture.completedFuture(null)).build();
        server.start();

        List<String> statuses = new CopyOnWriteArrayList<>();
        List<String> frames = new CopyOnWriteArrayList<>();
        List<String> full = new CopyOnWriteArrayList<>();
        EngineListener listener = new EngineListener() {
            @Override
            public void frame(String phone, Direction direction, byte[] wire) {
                frames.add(phone + " " + direction + " " + HexFormat.of().withUpperCase().formatHex(wire, 1, 3));
                full.add(phone + " " + direction + " " + HexFormat.of().withUpperCase().formatHex(wire));
            }

            @Override
            public void status(String phone, Status status, String detail) {
                statuses.add(phone + " " + status);
            }
        };
        ServerAddress addr = new ServerAddress("127.0.0.1", port);
        Fleet.Device a = new Fleet.Device(1, "13800000001", "粤BA0001", Jt808Version.V2019, addr,
                Duration.ofMillis(500), Duration.ofSeconds(30), false, false, Set.of());
        Fleet.Device b = new Fleet.Device(2, "13800000002", "粤BA0002", Jt808Version.V2013, addr,
                Duration.ofMillis(500), Duration.ofSeconds(30), false, false, Set.of());
        try (Fleet fleet = new Fleet(dir, listener)) {
            fleet.online(a, Duration.ZERO);
            fleet.online(b, Duration.ofMillis(200));
            waitFor(() -> statuses.contains("13800000001 ONLINE") && statuses.contains("13800000002 ONLINE"));
            assertThat(statuses).containsSubsequence("13800000001 CONNECTING", "13800000001 REGISTERING",
                    "13800000001 AUTHENTICATING", "13800000001 ONLINE");
            // 注册、注册应答、鉴权、位置都被旁路看到
            waitFor(() -> frames.contains("13800000001 UP 0200"));
            assertThat(frames).contains("13800000001 UP 0100", "13800000001 DOWN 8100", "13800000001 UP 0102",
                    "13800000001 DOWN 8001");
            assertThat(fleet.authCode("13800000001")).isNotBlank();

            // 2013 版心跳：7E 0002 0000 013800000002 0063 校验 7E
            byte[] hb = heartbeat2013("013800000002", 0x63);
            assertThat(fleet.sendWire("13800000002", hb)).isTrue();
            // 平台回 0x8001：应答流水号 0x0063、应答 ID 0x0002、结果 0
            waitFor(() -> full.stream().anyMatch(f -> f.startsWith("13800000002 DOWN 7E8001") && f.contains("0063000200")));
            assertThat(frames).contains("13800000002 UP 0002");

            // 下线：停掉、不再重连；原样发送失败
            fleet.offline("13800000001").get();
            assertThat(statuses).contains("13800000001 STOPPED");
            assertThat(fleet.terminal("13800000001")).isEmpty();
            assertThat(fleet.sendWire("13800000001", hb)).isFalse();

            // 重新上线：直接拿存下的鉴权码鉴权（不再注册）
            int registersBefore = (int) frames.stream().filter(f -> f.equals("13800000001 UP 0100")).count();
            statuses.clear();
            fleet.online(a, Duration.ZERO);
            waitFor(() -> statuses.contains("13800000001 ONLINE"));
            assertThat(frames.stream().filter(f -> f.equals("13800000001 UP 0100")).count()).isEqualTo(registersBefore);
            assertThat(fleet.terminal("13800000001")).isPresent();

            // 删除：鉴权码一起删
            fleet.remove("13800000002").get();
            assertThat(fleet.authCode("13800000002")).isNull();
        } finally {
            server.stop();
        }
    }

    @Test
    void invalidDeviceIsRejectedImmediately(@TempDir Path d) {
        try (Fleet fleet = new Fleet(d, EngineListener.NONE)) {
            Fleet.Device bad = new Fleet.Device(1, "1380000000123", "粤BA0001", Jt808Version.V2013,
                    new ServerAddress("127.0.0.1", 1), Duration.ofSeconds(10), Duration.ofSeconds(30), false, false, Set.of());
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> fleet.online(bad, Duration.ZERO))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("12 位");
        }
    }

    static byte[] heartbeat2013(String bcdPhone, int serial) {
        byte[] u = HexFormat.of().parseHex("00020000" + bcdPhone + String.format("%04X", serial) + "00");
        int cs = 0;
        for (int i = 0; i < u.length - 1; i++) {
            cs ^= u[i];
        }
        u[u.length - 1] = (byte) cs;
        byte[] f = new byte[u.length + 2];
        f[0] = 0x7E;
        System.arraycopy(u, 0, f, 1, u.length);
        f[f.length - 1] = 0x7E;
        return f;
    }

    private static void waitFor(BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + 20_000;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("等待超时");
            }
            Thread.sleep(50);
        }
    }
}
