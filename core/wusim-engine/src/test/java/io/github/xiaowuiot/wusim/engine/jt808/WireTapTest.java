package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WireTap 按 7E 切帧：半包、粘包、连续两个 7E、帧前的垃圾字节、超长帧
 */
class WireTapTest {

    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private static final String A = "7E000200000138000000010001" + "3B7E";
    private static final String B = "7E00020000013800000002000238" + "7E";

    private final List<String> seen = new ArrayList<>();
    private final EmbeddedChannel ch = new EmbeddedChannel(new WireTap("13800000001", new EngineListener() {
        @Override
        public void frame(String phone, Direction direction, byte[] wire) {
            seen.add(direction + " " + HEX.formatHex(wire));
        }
    }));

    @Test
    void wholeFrameIsReportedAndPassedThrough() {
        ch.writeInbound(buf(A));
        assertThat(seen).containsExactly("DOWN " + A);
        ByteBuf passed = ch.readInbound();
        assertThat(passed.readableBytes()).isEqualTo(A.length() / 2);
        passed.release();
    }

    @Test
    void halfPacketsAreJoined() {
        ch.writeInbound(buf(A.substring(0, 10)));
        assertThat(seen).isEmpty();
        ch.writeInbound(buf(A.substring(10)));
        assertThat(seen).containsExactly("DOWN " + A);
    }

    @Test
    void stickyPacketsAreSplit() {
        ch.writeInbound(buf(A + B));
        assertThat(seen).containsExactly("DOWN " + A, "DOWN " + B);
    }

    @Test
    void splitAcrossFrameBoundary() {
        String both = A + B;
        ch.writeInbound(buf(both.substring(0, A.length() + 4)));
        ch.writeInbound(buf(both.substring(A.length() + 4)));
        assertThat(seen).containsExactly("DOWN " + A, "DOWN " + B);
    }

    @Test
    void garbageBeforeFirstFlagIsIgnored() {
        ch.writeInbound(buf("0102" + A));
        assertThat(seen).containsExactly("DOWN " + A);
    }

    @Test
    void doubleFlagStartsAgain() {
        // 开始时先收到上一帧的结尾 7E，再收到一个完整帧
        ch.writeInbound(buf("7E" + A));
        assertThat(seen).containsExactly("DOWN " + A);
    }

    @Test
    void oversizedFrameIsDropped() {
        StringBuilder sb = new StringBuilder("7E");
        sb.append("01".repeat(64 * 1024 + 10));
        ch.writeInbound(buf(sb.toString()));
        // 超长后丢弃，后面的 7E 当成新帧的开始，接着的完整帧照常报
        ch.writeInbound(buf(A));
        assertThat(seen).containsExactly("DOWN " + A);
    }

    @Test
    void outboundBytesAreReportedAsIs() {
        ch.writeOutbound(buf(B));
        assertThat(seen).containsExactly("UP " + B);
        ByteBuf out = ch.readOutbound();
        assertThat(out.readableBytes()).isEqualTo(B.length() / 2);
        out.release();
    }

    private static ByteBuf buf(String hex) {
        return Unpooled.wrappedBuffer(HEX.parseHex(hex));
    }
}
