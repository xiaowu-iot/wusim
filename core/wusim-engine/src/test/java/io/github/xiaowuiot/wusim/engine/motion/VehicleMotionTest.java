package io.github.xiaowuiot.wusim.engine.motion;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

class VehicleMotionTest {

    private static final RouteBook BOOK = RouteBook.load();
    private static final Polyline SHORT = new Polyline("短路", List.of(new LatLng(22.54, 114.00), new LatLng(22.54, 114.02),
            new LatLng(22.55, 114.02)));
    private static final Polyline STRAIGHT = new Polyline("长直路", List.of(new LatLng(22.5, 114.0), new LatLng(22.5, 114.3)),
            new double[]{60});

    /**
     * 每条内置路线上各跑 3 小时（1 秒一步）：加速度、减速度不超过上限，没有瞬移，位置始终在折线上，
     * 里程等于一步一步走过的距离之和，速度不会离谱地超过道路限速
     */
    @Test
    void physicsHoldOnEveryBuiltInRoute() {
        for (int i = 0; i < BOOK.routes().size(); i++) {
            Polyline route = BOOK.routes().get(i);
            VehicleMotion m = new VehicleMotion(route, new SplittableRandom(i * 7919L));
            double startMileage = m.mileageMeters();
            double travelled = 0;
            double prevSpeed = m.speedKmh() / 3.6;
            double prevOffset = m.offset();
            LatLng prevPoint = m.snapshot().position();
            for (int t = 0; t < 3 * 3600; t++) {
                m.advance(1);
                double v = m.speedKmh() / 3.6;
                double dv = v - prevSpeed;
                String where = route.name() + " 第 " + t + " 秒";
                assertThat(dv).as("%s 加速", where).isLessThanOrEqualTo(VehicleMotion.MAX_ACCEL + 1e-9);
                assertThat(-dv).as("%s 减速", where).isLessThanOrEqualTo(VehicleMotion.HARD_BRAKE + 1e-9);
                double limit = route.limit(route.segmentAt(m.offset(), m.direction()));
                assertThat(v).as("%s 车速", where).isLessThanOrEqualTo(limit * 1.3);

                MotionSnapshot s = m.snapshot();
                assertThat(m.offset()).isBetween(0.0, route.length());
                assertThat(s.position()).isEqualTo(route.locate(m.offset()).point());
                // 直线距离不会超过这一秒沿路走的距离（到终点吸附时最多多 1 米）
                assertThat(GeoMath.distance(prevPoint, s.position())).as("%s 位移", where)
                        .isLessThanOrEqualTo(v + VehicleMotion.STOP_MARGIN + 0.01);
                if (!s.accOn()) {
                    assertThat(v).as("%s 熄火时车速", where).isZero();
                }
                travelled += Math.abs(m.offset() - prevOffset);
                prevOffset = m.offset();
                prevSpeed = v;
                prevPoint = s.position();
            }
            assertThat(m.mileageMeters() - startMileage).as("%s 里程", route.name()).isCloseTo(travelled, offset(1e-3));
            assertThat(travelled).as("%s 3 小时走的距离", route.name()).isBetween(15_000.0, 200_000.0);
        }
    }

    /**
     * 高速上开得快，城市道路上开得慢；过 90° 路口要减到 25 km/h 以下
     */
    @Test
    void speedFollowsRoadClassAndSlowsForTurns() {
        double[] sum = new double[2];
        long[] n = new long[2];
        for (int i = 0; i < BOOK.routes().size(); i++) {
            Polyline route = BOOK.routes().get(i);
            VehicleMotion m = new VehicleMotion(route, new SplittableRandom(i));
            for (int t = 0; t < 3600; t++) {
                m.advance(1);
                if (m.phase() != VehicleMotion.Phase.DRIVING) {
                    continue;
                }
                double limitKmh = route.limit(route.segmentAt(m.offset(), m.direction())) * 3.6;
                int k = limitKmh >= 100 ? 0 : limitKmh <= 60 ? 1 : -1;
                if (k >= 0) {
                    sum[k] += m.speedKmh();
                    n[k]++;
                }
            }
        }
        double expressway = sum[0] / n[0];
        double urban = sum[1] / n[1];
        assertThat(expressway).isBetween(70.0, 95.0);
        assertThat(urban).isBetween(25.0, 55.0);

        Polyline corner = new Polyline("路口", List.of(new LatLng(22.50, 114.00), new LatLng(22.50, 114.02),
                new LatLng(22.52, 114.02)), new double[]{60, 60});
        VehicleMotion m = new VehicleMotion(corner, new SplittableRandom(3), true, VehicleMotion.DEFAULT_MIN_REST);
        double atCorner = Double.NaN;
        double cornerAt = corner.distanceAt(1);
        for (int t = 0; t < 3600 && Double.isNaN(atCorner); t++) {
            double before = m.offset();
            m.advance(1);
            if ((before - cornerAt) * (m.offset() - cornerAt) <= 0 && before != m.offset()) {
                atCorner = m.speedKmh();
            }
        }
        assertThat(atCorner).isLessThan(25.0);
    }

    /**
     * 到终点：先怠速、再熄火（ACC 关）停一会儿、热车后掉头开回去
     */
    @Test
    void parksAtRouteEndThenTurnsAround() {
        VehicleMotion m = new VehicleMotion(SHORT, new SplittableRandom(11));
        int startDirection = m.direction();
        boolean parked = false;
        boolean drivingBack = false;
        for (int t = 0; t < 4 * 3600 && !drivingBack; t++) {
            m.advance(1);
            parked |= m.phase() == VehicleMotion.Phase.PARKED;
            drivingBack = parked && m.direction() != startDirection && m.phase() == VehicleMotion.Phase.DRIVING;
        }
        assertThat(parked).isTrue();
        assertThat(drivingBack).isTrue();
    }

    /**
     * 一直不停车的车（疲劳驾驶场景）不熄火，靠边休息后连续驾驶时间清零
     */
    @Test
    void nonstopVehicleOnlyRestsWhenToldTo() {
        VehicleMotion m = new VehicleMotion(SHORT, new SplittableRandom(5), true, Duration.ofSeconds(60));
        for (int t = 0; t < 2 * 3600; t++) {
            m.advance(1);
            assertThat(m.phase()).isNotEqualTo(VehicleMotion.Phase.PARKED);
        }
        assertThat(m.snapshot().continuousDriving()).isGreaterThanOrEqualTo(2 * 3600);
        m.pullOver(90);
        assertThat(m.resting()).isTrue();
        boolean parked = false;
        for (int t = 0; t < 600 && m.snapshot().continuousDriving() > 0; t++) {
            double before = m.speedKmh();
            m.advance(1);
            assertThat((before - m.speedKmh()) / 3.6).isLessThanOrEqualTo(VehicleMotion.HARD_BRAKE + 1e-9);
            parked |= m.phase() == VehicleMotion.Phase.PARKED;
        }
        assertThat(parked).isTrue();
        assertThat(m.snapshot().continuousDriving()).isZero();
        assertThat(m.snapshot().accOn()).isFalse();
    }

    /**
     * 正常的车到站会休息：一整天下来连续驾驶时间到不了疲劳预警（4 小时减 30 分钟）
     */
    @Test
    void normalDriversNeverReachFatigueWarning() {
        for (int i = 0; i < BOOK.routes().size(); i++) {
            VehicleMotion m = new VehicleMotion(BOOK.routes().get(i), new SplittableRandom(100 + i));
            long max = 0;
            for (int t = 0; t < 12 * 3600; t++) {
                m.advance(1);
                max = Math.max(max, m.snapshot().continuousDriving());
            }
            assertThat(max).as(BOOK.routes().get(i).name()).isLessThan(Duration.ofMinutes(210).toSeconds());
        }
    }

    @Test
    void headingFollowsTheRoadAndFlipsWhenReversing() {
        VehicleMotion m = new VehicleMotion(SHORT, new SplittableRandom(5), true, VehicleMotion.DEFAULT_MIN_REST);
        for (int t = 0; t < 600; t++) {
            m.advance(1);
            MotionSnapshot s = m.snapshot();
            // 刚到终点的那一秒车头还朝着来的方向，掉头后再看
            if (s.moving() && m.phase() == VehicleMotion.Phase.DRIVING) {
                double expected = SHORT.bearing(SHORT.segmentAt(m.offset(), m.direction()));
                if (m.direction() < 0) {
                    expected = GeoMath.normalize(expected + 180);
                }
                assertThat((double) s.heading()).isCloseTo(Math.round(expected) % 360, offset(1.0));
            }
        }
    }

    @Test
    void burstExceedsTheLimitThenRecovers() {
        VehicleMotion m = new VehicleMotion(STRAIGHT, new SplittableRandom(1), true, VehicleMotion.DEFAULT_MIN_REST);
        m.burst(115, 60);
        double max = 0;
        for (int t = 0; t < 120 && (m.bursting() || t == 0); t++) {
            m.advance(1);
            max = Math.max(max, m.speedKmh());
        }
        assertThat(max).isGreaterThan(105);
        assertThat(m.bursting()).isFalse();
        m.advance(60);
        assertThat(m.speedKmh()).isLessThan(65);
    }

    @Test
    void fuelDropsAndContinuousDrivingGrows() {
        VehicleMotion m = new VehicleMotion(STRAIGHT, new SplittableRandom(9), true, VehicleMotion.DEFAULT_MIN_REST);
        MotionSnapshot before = m.snapshot();
        m.advance(600);
        MotionSnapshot after = m.snapshot();
        assertThat(after.fuelLiters()).isLessThan(before.fuelLiters());
        assertThat(after.mileageKm() - before.mileageKm()).isBetween(3.0, 10.0);
        assertThat(after.continuousDriving()).isGreaterThanOrEqualTo(600);
        assertThat(after.accOn()).isTrue();
    }

    /**
     * 存档接回来：同一条路线接着开，位置、方向、里程、油量都对上；换了路线就不接
     */
    @Test
    void restoresStateFromThePreviousRun() {
        Polyline route = BOOK.routeFor(1);
        VehicleMotion first = new VehicleMotion(route, new SplittableRandom(1));
        first.advance(1800);
        VehicleState saved = VehicleState.decode(first.state().encode()).orElseThrow();

        VehicleMotion second = new VehicleMotion(route, new SplittableRandom(1));
        assertThat(second.restore(saved)).isTrue();
        assertThat(second.offset()).isCloseTo(first.offset(), offset(0.1));
        assertThat(second.direction()).isEqualTo(first.direction());
        assertThat(second.mileageMeters()).isCloseTo(first.mileageMeters(), offset(0.1));
        assertThat(second.snapshot().fuelLiters()).isCloseTo(first.snapshot().fuelLiters(), offset(0.06));
        assertThat(second.speedKmh()).isZero();
        assertThat(second.snapshot().accOn()).isTrue();

        assertThat(new VehicleMotion(BOOK.routeFor(2), new SplittableRandom(1)).restore(saved)).isFalse();
        assertThat(VehicleState.decode("坏的|1")).isEmpty();
    }
}
