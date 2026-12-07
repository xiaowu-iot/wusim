package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.AdasAlarm;
import io.github.xiaowuiot.protocol.adas.AlarmMark;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationBatch;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 补传场景生成的 0x0704：用协议库编码、再用协议库解码，确认类型是盲区补报、每包不超过 1023 字节、位置按时间顺序一个不少
 */
class BlindAreaBufferTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 1, 8, 0, 0);

    @Test
    void drainsIntoBlindAreaBatchesThatTheProtocolLibraryDecodes() {
        ActiveSafetyExtension.register();
        BlindAreaBuffer buffer = new BlindAreaBuffer();
        for (int i = 0; i < 95; i++) {
            Location l = new Location().setStatus(0b11).setLatitude(22.54 + i * 1e-4).setLongitude(114.05).setSpeed(36.5)
                    .setDirection(90).setTime(T0.plusSeconds(i * 10L)).putExtra(Location.EXTRA_MILEAGE, 123_456L + i)
                    .putExtra(Location.EXTRA_FUEL, 456L);
            if (i % 7 == 0) {
                // 带主动安全附加信息的位置更长，按条数装箱会超长
                l.putExtra(ActiveSafetyExtension.EXTRA_ADAS, new AdasAlarm().front(30, 8).base(i, SafetyAlarm.FLAG_NONE,
                        AdasAlarm.HEADWAY, 1, 36, 22.54, 114.05, T0, new AlarmMark("S000001", T0, 0, 3)));
            }
            buffer.add(l);
        }

        List<LocationBatch> batches = buffer.drain(Jt808Version.V2019, "13800000001");
        assertThat(buffer.isEmpty()).isTrue();
        assertThat(batches).hasSizeGreaterThan(1);

        EmbeddedChannel terminal = new EmbeddedChannel();
        EmbeddedChannel platform = new EmbeddedChannel();
        Jt808Codecs.addTo(terminal.pipeline());
        Jt808Codecs.addTo(platform.pipeline());
        try {
            int serial = 0;
            for (LocationBatch b : batches) {
                terminal.writeOutbound(new Jt808Message(Jt808Header.of(Jt808Version.V2019, "13800000001",
                        MessageId.LOCATION_BATCH, serial++), b));
            }
            ByteBuf buf;
            while ((buf = terminal.readOutbound()) != null) {
                platform.writeInbound(buf);
            }
            List<Location> all = new ArrayList<>();
            Object o;
            while ((o = platform.readInbound()) != null) {
                Jt808Message m = (Jt808Message) o;
                assertThat(m.getMsgId()).isEqualTo(MessageId.LOCATION_BATCH);
                assertThat(m.getHeader().isSubpackage()).isFalse();
                assertThat(m.getHeader().getBodyLength()).isLessThanOrEqualTo(BlindAreaBuffer.MAX_BODY);
                LocationBatch batch = m.getBody();
                assertThat(batch.isBlindArea()).isTrue();
                all.addAll(batch.getLocations());
            }
            assertThat(all).hasSize(95);
            for (int i = 0; i < all.size(); i++) {
                assertThat(all.get(i).getTime()).isEqualTo(T0.plusSeconds(i * 10L));
                assertThat(all.get(i).getMileageKm()).isEqualTo((123_456 + i) / 10.0);
            }
            assertThat(all.get(0).getExtras()).containsKey(ActiveSafetyExtension.EXTRA_ADAS);
        } finally {
            terminal.finishAndReleaseAll();
            platform.finishAndReleaseAll();
        }
    }

    @Test
    void keepsOnlyTheLatestWhenFull() {
        BlindAreaBuffer buffer = new BlindAreaBuffer(3);
        for (int i = 0; i < 5; i++) {
            buffer.add(new Location().setTime(T0.plusSeconds(i)).setLatitude(22.5).setLongitude(114));
        }
        assertThat(buffer.size()).isEqualTo(3);
        assertThat(buffer.dropped()).isEqualTo(2);
        List<Location> left = buffer.drain(Jt808Version.V2013, "13800000001").getFirst().getLocations();
        assertThat(left).extracting(Location::getTime).containsExactly(T0.plusSeconds(2), T0.plusSeconds(3), T0.plusSeconds(4));
    }
}
