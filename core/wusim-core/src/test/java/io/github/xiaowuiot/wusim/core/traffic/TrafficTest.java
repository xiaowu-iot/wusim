package io.github.xiaowuiot.wusim.core.traffic;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class TrafficTest {

    private static final byte[] HEARTBEAT = HexFormat.of().parseHex("7E000200000138000000010001" + "3B7E");
    /** 0x0200 2013 版，纬度 22.543096、经度 114.057865、速度 45.5 */
    private static final byte[] LOCATION = HexFormat.of().parseHex(
            "7E0200001C013800000001000200000000000C0003" + "0157FAF8" + "06CC6289" + "001E01C7005A" + "261206102030" + "887E");

    @Test
    void ringKeepsLatestAndFindsById() {
        List<Map<String, ?>> pushed = new CopyOnWriteArrayList<>();
        try (Traffic t = new Traffic(5, pushed::add)) {
            for (int i = 0; i < 8; i++) {
                t.frame("13800000001", EngineListener.Direction.UP, HEARTBEAT);
            }
            t.drain();
            assertThat(t.size()).isEqualTo(5);
            assertThat(t.get(3)).isEmpty();
            assertThat(t.get(4)).isPresent();
            assertThat(t.get(8).orElseThrow().msgId).isEqualTo("0x0002");
            assertThat(t.get(8).orElseThrow().state).isEqualTo("ok");
            assertThat(t.query(e -> true, 100)).extracting(e -> e.id).containsExactly(4L, 5L, 6L, 7L, 8L);
            assertThat(t.query(e -> true, 2)).extracting(e -> e.id).containsExactly(7L, 8L);
            assertThat(pushed).hasSize(1);

            t.clear();
            assertThat(t.size()).isZero();
            assertThat(t.get(8)).isEmpty();
            t.frame("13800000001", EngineListener.Direction.DOWN, HEARTBEAT);
            t.drain();
            assertThat(t.query(e -> true, 100)).extracting(e -> e.id).containsExactly(9L);
        }
    }

    @Test
    void summaryAndChecksumState() {
        try (Traffic t = new Traffic(10, m -> {
        })) {
            t.frame("13800000001", EngineListener.Direction.UP, LOCATION);
            byte[] bad = HEARTBEAT.clone();
            bad[bad.length - 2] = 0x00;
            t.frame("13800000001", EngineListener.Direction.UP, bad);
            t.drain();
            Traffic.Entry loc = t.get(1).orElseThrow();
            assertThat(loc.msgId).isEqualTo("0x0200");
            assertThat(loc.serial).isEqualTo(2);
            assertThat(loc.sum).containsEntry("speed", 45.5);
            assertThat((double) loc.sum.get("lat")).isEqualTo(22.543096);
            assertThat(t.get(2).orElseThrow().state).isEqualTo("checksum");
        }
    }
}
