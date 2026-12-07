package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.GbFrameDecoder;
import io.github.xiaowuiot.wusim.engine.motion.LatLng;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;
import io.github.xiaowuiot.wusim.engine.motion.VehicleMotion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

/**
 * 模拟器编出来的 32960 帧，用协议库的切包器和解析器解回来，字段一个个对。
 */
class Gb32960FramesTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 4, 9, 30, 15);
    private static final String VIN = Gb32960Frames.vinOf(7);

    @Test
    void vinIsSeventeenCharsWithoutAmbiguousLetters() {
        assertThat(VIN).hasSize(17).doesNotContainAnyWhitespaces().doesNotContain("I", "O", "Q");
    }

    @Test
    void loginHeartbeatLogoutRoundTrip() {
        List<GbFrame> frames = decode(Gb32960Frames.login(VIN, T0, 3, "89860000000000000007"),
                Gb32960Frames.heartbeat(VIN), Gb32960Frames.logout(VIN, T0.plusMinutes(5), 3));
        assertThat(frames).hasSize(3);

        GbFrame login = frames.get(0);
        assertThat(login.command).isEqualTo(Gb32960.LOGIN);
        assertThat(login.isRequest()).isTrue();
        assertThat(login.vin).isEqualTo(VIN);
        Gb32960.Login l = Gb32960.Login.decode(login.data);
        assertThat(l.time).isEqualTo(T0);
        assertThat(l.serial).isEqualTo(3);
        assertThat(l.iccid).isEqualTo("89860000000000000007");

        assertThat(frames.get(1).command).isEqualTo(Gb32960.HEARTBEAT);
        assertThat(frames.get(1).data).isEmpty();

        GbFrame logout = frames.get(2);
        assertThat(logout.command).isEqualTo(Gb32960.LOGOUT);
        assertThat(logout.data).hasSize(8);
        assertThat(logout.data[6] << 8 | logout.data[7]).isEqualTo(3);
    }

    @Test
    void realtimeFromBatteryModelDecodes() {
        BatteryModel battery = new BatteryModel(new SplittableRandom(1));
        MotionSnapshot moving = new MotionSnapshot(new LatLng(22.541234, 114.065432), 48.5, 90, 12345.6, 40, true,
                VehicleMotion.Phase.DRIVING, 600, "测试");
        Gb32960.Realtime data = battery.next(moving, 10, T0);

        GbFrame frame = decode(Gb32960Frames.realtime(VIN, data)).getFirst();
        assertThat(frame.command).isEqualTo(Gb32960.REALTIME);
        Gb32960.Realtime r = Gb32960.Realtime.decode(frame.data);
        assertThat(r.time).isEqualTo(T0);
        assertThat(r.vehicleStatus).isEqualTo(1);
        assertThat(r.speed).isEqualTo(48.5);
        assertThat(r.mileage).isEqualTo(12345.6);
        assertThat(r.soc).isEqualTo(data.soc).isBetween(1, 100);
        assertThat(r.voltage).isCloseTo(data.voltage, offset(0.05));
        assertThat(r.current).isCloseTo(data.current, offset(0.05));
        assertThat(r.located).isTrue();
        assertThat(r.lat).isCloseTo(22.541234, offset(1e-6));
        assertThat(r.lng).isCloseTo(114.065432, offset(1e-6));
        assertThat(r.motors).hasSize(1);
        assertThat(r.motors.getFirst().rpm).isEqualTo(data.motors.getFirst().rpm);
        assertThat(r.motors.getFirst().torque).isCloseTo(data.motors.getFirst().torque, offset(0.05));
        assertThat(r.maxCellVoltage).isCloseTo(data.maxCellVoltage, offset(0.001));
        assertThat(r.minTemp).isEqualTo(data.minTemp);
        assertThat(r.cellVoltages).hasSize(BatteryModel.REPORTED_CELLS);
        assertThat(r.probeTemps).hasSize(BatteryModel.PROBES);
    }

    /**
     * SOC 低于 20% 报一级报警，平台解出来是"SOC 低报警"；停车熄火且电量低时开始充电，电流为负
     */
    @Test
    void lowSocRaisesAlarmAndStartsCharging() {
        BatteryModel battery = new BatteryModel(new SplittableRandom(2));
        double mileage = 0;
        Gb32960.Realtime last = null;
        for (int i = 0; i < 2000 && battery.soc() >= 19; i++) {
            mileage += 1;
            last = battery.next(new MotionSnapshot(new LatLng(22.5, 114), 60, 0, mileage, 30, true,
                    VehicleMotion.Phase.DRIVING, 0, "测试"), 60, T0);
        }
        assertThat(last).isNotNull();
        Gb32960.Realtime r = Gb32960.Realtime.decode(decode(Gb32960Frames.realtime(VIN, last)).getFirst().data);
        assertThat(r.alarmLevel).isEqualTo(1);
        assertThat(r.alarmNames()).containsExactly("SOC 低报警");

        Gb32960.Realtime parked = battery.next(new MotionSnapshot(new LatLng(22.5, 114), 0, 0, mileage, 30, false,
                VehicleMotion.Phase.PARKED, 0, "测试"), 600, T0);
        assertThat(battery.charging()).isTrue();
        assertThat(parked.chargeStatus).isEqualTo(1);
        assertThat(parked.current).isNegative();
    }

    private static List<GbFrame> decode(GbFrame... frames) {
        ByteBuf all = Unpooled.buffer();
        for (GbFrame f : frames) {
            f.encode(all);
        }
        EmbeddedChannel ch = new EmbeddedChannel(new GbFrameDecoder());
        try {
            // 一个字节一个字节地喂，顺便确认半包处理没问题
            while (all.isReadable()) {
                ch.writeInbound(all.readRetainedSlice(1));
            }
            List<GbFrame> list = new ArrayList<>();
            Object o;
            while ((o = ch.readInbound()) != null) {
                list.add((GbFrame) o);
            }
            return list;
        } finally {
            all.release();
            ch.finishAndReleaseAll();
        }
    }
}
