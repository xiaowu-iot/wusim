package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.motion.GeoMath;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleMotion;
import io.github.xiaowuiot.wusim.engine.safety.SafetyAlarmGenerator;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 按默认参数模拟一支 30 台车的车队跑 3 小时（每 10 秒一个点，和默认上报间隔一致），看平台收到的数据像不像真车队：
 * 同一时刻只有极少数车在报警，主动安全报警每车每行驶小时几条，按点算的轨迹里程和里程表对得上。
 */
class FleetRealismTest {

    private static final int VEHICLES = 30;
    private static final int HOURS = 3;
    private static final int REPORT_SECONDS = 10;

    private record Vehicle(VehicleMotion motion, TerminalSettings settings, AlarmState alarms, SafetyAlarmGenerator safety) {
    }

    @Test
    void anAfternoonOfFleetDataLooksReal() {
        SimulatorOptions options = SimulatorOptions.builder().count(VEHICLES).noFaults(true).build();
        RouteBook book = RouteBook.load();
        List<Vehicle> fleet = new ArrayList<>();
        for (int no = 1; no <= VEHICLES; no++) {
            TerminalProfile profile = new TerminalProfile(no, options.phoneOf(no), TerminalProfile.plateOf("粤B", no),
                    Jt808Version.V2019, EnumSet.noneOf(Fault.class));
            TerminalSettings settings = new TerminalSettings(profile, options.server(), options.heartbeatInterval(),
                    options.reportInterval(), Duration.ofHours(4), Duration.ofMinutes(30), VehicleMotion.DEFAULT_MIN_REST);
            fleet.add(new Vehicle(new VehicleMotion(book.routeFor(no), new SplittableRandom(no)), settings, new AlarmState(),
                    new SafetyAlarmGenerator(profile.terminalId(), options.safetyInterval(), new SplittableRandom(-no))));
        }
        double[] odometerStart = fleet.stream().mapToDouble(v -> v.motion().mileageMeters()).toArray();
        double[] gpsMeters = new double[VEHICLES];
        MotionSnapshot[] last = fleet.stream().map(v -> v.motion().snapshot()).toArray(MotionSnapshot[]::new);
        LocalDateTime t0 = LocalDateTime.of(2026, 12, 1, 13, 0);
        int samples = 0;
        int alarmingSamples = 0;
        int maxAlarmingAtOnce = 0;
        int safetyAlarms = 0;
        double drivingSeconds = 0;
        for (int t = REPORT_SECONDS; t <= HOURS * 3600; t += REPORT_SECONDS) {
            long now = t * 1000L;
            int alarmingNow = 0;
            for (int i = 0; i < VEHICLES; i++) {
                Vehicle v = fleet.get(i);
                v.motion().advance(REPORT_SECONDS);
                MotionSnapshot s = v.motion().snapshot();
                gpsMeters[i] += GeoMath.distance(last[i].position(), s.position());
                if (s.speedKmh() >= 10) {
                    drivingSeconds += REPORT_SECONDS;
                }
                last[i] = s;
                long alarm = v.alarms().evaluate(s, v.settings(), now);
                samples++;
                if (alarm != 0) {
                    alarmingSamples++;
                    alarmingNow++;
                }
                Location loc = new Location().setLatitude(s.position().lat()).setLongitude(s.position().lng())
                        .setSpeed(s.speedKmh()).setTime(t0.plusSeconds(t));
                if (v.safety().maybeAttach(loc, s, now).isPresent()) {
                    assertThat(s.speedKmh()).isGreaterThanOrEqualTo(10);
                    safetyAlarms++;
                }
            }
            maxAlarmingAtOnce = Math.max(maxAlarmingAtOnce, alarmingNow);
        }
        double alarmingShare = (double) alarmingSamples / samples;
        double safetyPerDrivingHour = safetyAlarms / (drivingSeconds / 3600);
        assertThat(alarmingShare).as("报警点占比").isLessThan(0.02);
        assertThat(maxAlarmingAtOnce).as("同一时刻报警的车").isLessThanOrEqualTo(3);
        assertThat(safetyPerDrivingHour).as("每车每行驶小时的主动安全报警").isBetween(1.5, 5.0);
        for (int i = 0; i < VEHICLES; i++) {
            double odometer = fleet.get(i).motion().mileageMeters() - odometerStart[i];
            // 10 秒一个点连成的折线在弯道上会抄一点近路，但和里程表差不了多少
            assertThat(gpsMeters[i]).as("%d 号车按点算的里程", i + 1).isBetween(odometer * 0.95, odometer + 1e-6);
            assertThat(odometer).as("%d 号车 %d 小时的里程", i + 1, HOURS).isBetween(15_000.0, 200_000.0);
        }
    }
}
