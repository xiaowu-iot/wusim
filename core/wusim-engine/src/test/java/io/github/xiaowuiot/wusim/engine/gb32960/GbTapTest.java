package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GbTapTest {

    /** ## 01 FE VIN(17) 01 0002 AABB 校验 */
    private static String frame(String cmd, String data) {
        String vin = HexFormat.of().formatHex("LWSIM000000000001".getBytes());
        return "2323" + cmd + "FE" + vin + "01" + String.format("%04X", data.length() / 2) + data + "00";
    }

    @Test
    void splitsStickyAndHalfFrames() {
        List<String> seen = new ArrayList<>();
        GbTap tap = new GbTap("LWSIM000000000001", new EngineListener() {
            @Override
            public void frame(String phone, Direction direction, byte[] wire) {
                seen.add(direction + " " + HexFormat.of().withUpperCase().formatHex(wire, 2, 3) + " " + wire.length);
            }
        });
        String a = frame("01", "AABB");
        String b = frame("02", "0102030405");
        byte[] all = HexFormat.of().parseHex("FFFF" + a + b);
        tap.accept(java.util.Arrays.copyOfRange(all, 0, 20));
        assertThat(seen).isEmpty();
        tap.accept(java.util.Arrays.copyOfRange(all, 20, 40));
        tap.accept(java.util.Arrays.copyOfRange(all, 40, all.length));
        assertThat(seen).containsExactly("DOWN 01 27", "DOWN 02 30");
    }
}
