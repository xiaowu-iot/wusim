package io.github.xiaowuiot.wusim.engine.motion;

/**
 * 球面上的距离、方位角、插值。路线都在一个城市里，几公里的尺度上用球面公式足够准，不需要椭球。
 */
public final class GeoMath {

    public static final double EARTH_RADIUS_M = 6_371_008.8;

    private GeoMath() {
    }

    /**
     * 两点之间的大圆距离（米），haversine 公式：距离很近时也不会有数值误差
     */
    public static double distance(LatLng a, LatLng b) {
        double p1 = Math.toRadians(a.lat());
        double p2 = Math.toRadians(b.lat());
        double dp = p2 - p1;
        double dl = Math.toRadians(b.lng() - a.lng());
        double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
    }

    /**
     * 从 a 看 b 的方位角，正北为 0，顺时针 0~359（808 的方向字段就是这个定义）
     */
    public static double bearing(LatLng a, LatLng b) {
        double p1 = Math.toRadians(a.lat());
        double p2 = Math.toRadians(b.lat());
        double dl = Math.toRadians(b.lng() - a.lng());
        double y = Math.sin(dl) * Math.cos(p2);
        double x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return normalize(Math.toDegrees(Math.atan2(y, x)));
    }

    /**
     * 线段上按比例插值。几百米的线段上，经纬度线性插值和大圆插值的差别在厘米级
     */
    public static LatLng interpolate(LatLng a, LatLng b, double t) {
        double k = Math.clamp(t, 0.0, 1.0);
        return new LatLng(a.lat() + (b.lat() - a.lat()) * k, a.lng() + (b.lng() - a.lng()) * k);
    }

    /**
     * 从 p 出发沿方位角走 meters 米到达的点
     */
    public static LatLng offset(LatLng p, double bearingDeg, double meters) {
        double d = meters / EARTH_RADIUS_M;
        double br = Math.toRadians(bearingDeg);
        double p1 = Math.toRadians(p.lat());
        double l1 = Math.toRadians(p.lng());
        double p2 = Math.asin(Math.sin(p1) * Math.cos(d) + Math.cos(p1) * Math.sin(d) * Math.cos(br));
        double l2 = l1 + Math.atan2(Math.sin(br) * Math.sin(d) * Math.cos(p1), Math.cos(d) - Math.sin(p1) * Math.sin(p2));
        return new LatLng(Math.toDegrees(p2), Math.toDegrees(l2));
    }

    public static double normalize(double deg) {
        double d = deg % 360;
        return d < 0 ? d + 360 : d;
    }
}
