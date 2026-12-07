package io.github.xiaowuiot.wusim.engine.motion;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

class PolylineTest {

    /** 赤道附近：经度 0.01° ≈ 1113 米，纬度 0.01° ≈ 1112 米 */
    private static final LatLng A = new LatLng(0, 0);
    private static final LatLng B = new LatLng(0, 0.01);
    private static final LatLng C = new LatLng(0.01, 0.01);

    @Test
    void lengthIsSumOfSegments() {
        Polyline p = new Polyline("测试", List.of(A, B, C));
        assertThat(p.length()).isCloseTo(GeoMath.distance(A, B) + GeoMath.distance(B, C), offset(1e-6));
        assertThat(GeoMath.distance(A, B)).isCloseTo(1112.0, offset(2.0));
        assertThat(p.distanceAt(1)).isCloseTo(GeoMath.distance(A, B), offset(1e-6));
    }

    @Test
    void locateInterpolatesInsideSegments() {
        Polyline p = new Polyline("测试", List.of(A, B, C));
        double ab = GeoMath.distance(A, B);

        Polyline.Position mid = p.locate(ab / 2);
        assertThat(mid.segment()).isZero();
        assertThat(mid.point().lat()).isCloseTo(0, offset(1e-9));
        assertThat(mid.point().lng()).isCloseTo(0.005, offset(1e-6));
        // 向东
        assertThat(mid.bearing()).isCloseTo(90, offset(0.01));

        Polyline.Position second = p.locate(ab + GeoMath.distance(B, C) / 4);
        assertThat(second.segment()).isEqualTo(1);
        assertThat(second.point().lng()).isCloseTo(0.01, offset(1e-9));
        assertThat(second.point().lat()).isCloseTo(0.0025, offset(1e-6));
        // 向北
        assertThat(second.bearing()).isCloseTo(0, offset(0.01));

        // 正好落在拐点上
        assertThat(p.locate(ab).point().lng()).isCloseTo(0.01, offset(1e-9));
    }

    @Test
    void locateClampsAtBothEnds() {
        Polyline p = new Polyline("测试", List.of(A, B, C));
        assertThat(p.locate(-50).point()).isEqualTo(A);
        LatLng end = p.locate(p.length() + 100).point();
        assertThat(end.lat()).isCloseTo(C.lat(), offset(1e-9));
        assertThat(end.lng()).isCloseTo(C.lng(), offset(1e-9));
    }

    @Test
    void segmentAtDependsOnDirectionOnlyAtVertices() {
        Polyline p = new Polyline("测试", List.of(A, B, C));
        double ab = p.distanceAt(1);
        assertThat(p.segmentAt(ab, 1)).isEqualTo(1);
        assertThat(p.segmentAt(ab, -1)).isZero();
        assertThat(p.segmentAt(ab / 2, -1)).isZero();
        assertThat(p.segmentAt(0, -1)).isZero();
        assertThat(p.segmentAt(p.length(), 1)).isEqualTo(1);
    }

    @Test
    void rejectsDegenerateRoutes() {
        assertThatThrownBy(() -> new Polyline("x", List.of(A))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Polyline("x", List.of(A, A))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Polyline("x", List.of(A, B), new double[]{60, 60})).hasMessageContaining("限速表");
    }

    /**
     * 过弯速度：直行不限；路口 90° 转弯按 15 米半径约 20 km/h；半径 300 米的弯道（每 30 米一个点）约 √(2×300) m/s
     */
    @Test
    void cornerSpeedsFollowTheGeometry() {
        Polyline turn = new Polyline("路口", List.of(A, B, C));
        assertThat(turn.cornerSpeed(0)).isInfinite();
        assertThat(turn.cornerSpeed(1) * 3.6).isCloseTo(Math.sqrt(Polyline.LATERAL_ACCEL * Polyline.JUNCTION_RADIUS_M) * 3.6,
                offset(0.5));

        LatLng center = new LatLng(22.5, 114.0);
        List<LatLng> arc = new ArrayList<>();
        for (int i = 0; i <= 20; i++) {
            arc.add(GeoMath.offset(center, i * 30 / 300.0 * 180 / Math.PI, 300));
        }
        Polyline curve = new Polyline("弯道", arc);
        assertThat(curve.cornerSpeed(10)).isCloseTo(Math.sqrt(Polyline.LATERAL_ACCEL * 300), offset(1.5));

        Polyline straight = new Polyline("直路", List.of(A, new LatLng(0, 0.005), B));
        assertThat(straight.cornerSpeed(1)).isInfinite();
    }

    /**
     * 内置路线：沿 OSRM 算出的真实道路，都在深圳范围内，长度合理，没有跳点，限速都是常见的几档，高速和城市道路都有
     */
    @Test
    void builtInRoutesFollowRealRoadsInShenzhen() {
        RouteBook book = RouteBook.load();
        assertThat(book.routes()).hasSizeGreaterThanOrEqualTo(20);
        assertThat(book.totalLength()).isBetween(400_000.0, 1_000_000.0);
        assertThat(book.routeFor(1)).isSameAs(book.routeFor(1 + book.routes().size()));
        Set<Double> limits = Set.of(30.0, 50.0, 60.0, 80.0, 100.0);
        double expressway = 0;
        double urban = 0;
        for (Polyline r : book.routes()) {
            assertThat(r.length()).as(r.name()).isBetween(3_000.0, 60_000.0);
            assertThat(r.points()).as(r.name()).allSatisfy(p -> {
                assertThat(p.lat()).isBetween(22.4, 22.9);
                assertThat(p.lng()).isBetween(113.7, 114.6);
            });
            LatLng first = r.points().getFirst();
            LatLng last = r.points().getLast();
            // 沿路走比直线远，但不会绕得离谱
            assertThat(r.length() / GeoMath.distance(first, last)).as(r.name()).isBetween(1.0, 3.0);
            for (int i = 0; i + 1 < r.points().size(); i++) {
                double len = r.distanceAt(i + 1) - r.distanceAt(i);
                assertThat(len).as("%s 第 %d 段", r.name(), i).isLessThan(3_000);
                double kmh = Math.round(r.limit(i) * 3.6);
                assertThat(limits).as(r.name()).contains(kmh);
                if (kmh >= 80) {
                    expressway += len;
                } else {
                    urban += len;
                }
            }
        }
        assertThat(expressway / book.totalLength()).isBetween(0.2, 0.7);
        assertThat(urban / book.totalLength()).isBetween(0.3, 0.8);
    }

    @Test
    void parsesLimitsPolylinesAndPlainPoints() {
        // Google 折线编码文档里的例子，按 6 位精度解出来是文档坐标的十分之一
        RouteBook book = RouteBook.parse(List.of(
                "# 注释",
                "route 编码",
                "limits 0:50 1:100",
                "polyline _p~iF~ps|U_ulLnnqC_mqNvxq`@",
                "",
                "route 逐点",
                "22.5,114.0",
                "22.5,114.01"));
        Polyline encoded = book.routes().getFirst();
        assertThat(encoded.points()).containsExactly(new LatLng(3.85, -12.02), new LatLng(4.07, -12.095),
                new LatLng(4.3252, -12.6453));
        assertThat(encoded.limit(0) * 3.6).isCloseTo(50, offset(1e-9));
        assertThat(encoded.limit(1) * 3.6).isCloseTo(100, offset(1e-9));
        Polyline plain = book.routes().get(1);
        assertThat(plain.limit(0) * 3.6).isCloseTo(Polyline.DEFAULT_LIMIT_KMH, offset(1e-9));
        assertThat(plain.length()).isCloseTo(1027, offset(2.0));
    }

    @Test
    void parseReportsLineNumbers() {
        assertThatThrownBy(() -> RouteBook.parse(List.of("route 一", "22.5,114.0", "abc")))
                .hasMessageContaining("第 3 行");
        assertThatThrownBy(() -> RouteBook.parse(List.of("route 一", "limits 5:60 2:80", "22.5,114.0", "22.5,114.01")))
                .hasMessageContaining("第 2 行");
        assertThatThrownBy(() -> RouteBook.parse(List.of("route 一", "polyline _p~iF~ps|U_ulL")))
                .hasMessageContaining("第 2 行");
        assertThatThrownBy(() -> RouteBook.parse(List.of("22.5,114.0"))).hasMessageContaining("route");
    }

    @Test
    void offsetAndBearingAreConsistent() {
        LatLng p = new LatLng(22.54, 114.05);
        LatLng q = GeoMath.offset(p, 45, 1000);
        assertThat(GeoMath.distance(p, q)).isCloseTo(1000, offset(0.5));
        assertThat(GeoMath.bearing(p, q)).isCloseTo(45, offset(0.1));
    }
}
