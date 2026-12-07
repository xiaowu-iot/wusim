package io.github.xiaowuiot.wusim.engine.motion;

import java.util.Arrays;
import java.util.List;

/**
 * 一条沿道路的折线路线，不可变。构造时算好每个拐点的累计里程、每段的方位角和限速、每个拐点的过弯速度，
 * 之后"走到第几米在哪、限速多少、前面的弯要减到多少"都是查表或一次二分查找：几千台车每秒都要算，不能每次从头累加。
 */
public final class Polyline {

    /** 没有限速表时按城市主干道算 */
    public static final double DEFAULT_LIMIT_KMH = 60;
    /** 过弯允许的横向加速度 m/s²：货车舒适过弯的水平 */
    static final double LATERAL_ACCEL = 2.0;
    /** 路口 90° 转弯的转弯半径（米），角度越大半径越小 */
    static final double JUNCTION_RADIUS_M = 15;

    private final String name;
    private final List<LatLng> points;
    private final double[] cumulative;
    /** 每段顺着拐点顺序的方位角 */
    private final double[] bearings;
    /** 每段的限速 m/s */
    private final double[] limits;
    /** 每个拐点的过弯速度上限 m/s，直行和两个端点是无穷大 */
    private final double[] cornerSpeeds;

    public Polyline(String name, List<LatLng> points) {
        this(name, points, null);
    }

    /**
     * @param limitsKmh 每段的限速（km/h），长度是点数减 1；null 表示全部按 {@link #DEFAULT_LIMIT_KMH}
     */
    public Polyline(String name, List<LatLng> points, double[] limitsKmh) {
        this.name = name;
        this.points = List.copyOf(points);
        int n = this.points.size();
        if (n < 2) {
            throw new IllegalArgumentException("路线 " + name + " 至少要两个点");
        }
        if (limitsKmh != null && limitsKmh.length != n - 1) {
            throw new IllegalArgumentException("路线 " + name + " 的限速表长度 " + limitsKmh.length + " 和路段数 " + (n - 1) + " 不一致");
        }
        this.cumulative = new double[n];
        this.bearings = new double[n - 1];
        this.limits = new double[n - 1];
        for (int i = 1; i < n; i++) {
            LatLng a = this.points.get(i - 1);
            LatLng b = this.points.get(i);
            double len = GeoMath.distance(a, b);
            cumulative[i] = cumulative[i - 1] + len;
            // 重合的点没有方向，沿用上一段的，免得航向跳一下
            bearings[i - 1] = len > 0 || i == 1 ? GeoMath.bearing(a, b) : bearings[i - 2];
            limits[i - 1] = (limitsKmh == null ? DEFAULT_LIMIT_KMH : limitsKmh[i - 1]) / 3.6;
        }
        if (length() <= 0) {
            throw new IllegalArgumentException("路线 " + name + " 长度为 0");
        }
        this.cornerSpeeds = new double[n];
        Arrays.fill(cornerSpeeds, Double.POSITIVE_INFINITY);
        for (int i = 1; i < n - 1; i++) {
            cornerSpeeds[i] = computeCornerSpeed(i);
        }
    }

    /**
     * 拐点处的过弯速度 √(横向加速度 × 半径)。半径取两种估计里小的那个：
     * 抽稀后的弯道是一串小角度拐点，半径 ≈ 相邻短边的一半 / tan(偏转角 / 2)；
     * 路口转弯在地图上只有一个大角度拐点、两边都很长，半径按路口的尺度，90° 时 15 米，角度越大越小
     */
    private double computeCornerSpeed(int i) {
        double turn = Math.abs(GeoMath.normalize(bearings[i] - bearings[i - 1] + 180) - 180);
        if (turn < 1) {
            return Double.POSITIVE_INFINITY;
        }
        double half = Math.min(cumulative[i] - cumulative[i - 1], cumulative[i + 1] - cumulative[i]) / 2;
        double curve = half / Math.tan(Math.toRadians(turn) / 2);
        double junction = JUNCTION_RADIUS_M * (90 / turn) * (90 / turn);
        return Math.sqrt(LATERAL_ACCEL * Math.min(curve, junction));
    }

    public String name() {
        return name;
    }

    public List<LatLng> points() {
        return points;
    }

    /**
     * 全长（米）
     */
    public double length() {
        return cumulative[cumulative.length - 1];
    }

    /**
     * 第 i 个拐点的累计里程（米）
     */
    public double distanceAt(int i) {
        return cumulative[i];
    }

    /**
     * 第 i 段的限速 m/s
     */
    public double limit(int segment) {
        return limits[segment];
    }

    /**
     * 第 i 个拐点的过弯速度上限 m/s，不用减速时是无穷大
     */
    public double cornerSpeed(int vertex) {
        return cornerSpeeds[vertex];
    }

    /**
     * 第 i 段顺着拐点顺序的方位角
     */
    public double bearing(int segment) {
        return bearings[segment];
    }

    /**
     * 行驶方向上 distance 处所在的路段。正好在拐点上时，正向算拐点后面那段，反向算拐点前面那段
     *
     * @param direction 1 顺着拐点顺序，-1 反过来
     */
    public int segmentAt(double distance, int direction) {
        int i = Arrays.binarySearch(cumulative, Math.clamp(distance, 0.0, length()));
        // 没命中时返回 -(插入点)-1，所在线段是 [插入点-1, 插入点]
        int seg = i >= 0 ? (direction > 0 ? i : i - 1) : -i - 2;
        return Math.clamp(seg, 0, cumulative.length - 2);
    }

    /**
     * 沿路线走 distance 米时的位置和行进方向（顺着拐点顺序的方向）。超出两端时停在端点
     */
    public Position locate(double distance) {
        double d = Math.clamp(distance, 0.0, length());
        int seg = segmentAt(d, 1);
        LatLng a = points.get(seg);
        LatLng b = points.get(seg + 1);
        double segLength = cumulative[seg + 1] - cumulative[seg];
        double t = segLength <= 0 ? 0 : (d - cumulative[seg]) / segLength;
        return new Position(GeoMath.interpolate(a, b, t), bearings[seg], seg);
    }

    /**
     * 路线上的一个位置
     *
     * @param point   坐标
     * @param bearing 所在线段顺着拐点顺序的方位角
     * @param segment 所在线段序号（从 0 开始）
     */
    public record Position(LatLng point, double bearing, int segment) {
    }

    @Override
    public String toString() {
        return String.format("%s（%d 个点，%.1f 公里）", name, points.size(), length() / 1000);
    }
}
