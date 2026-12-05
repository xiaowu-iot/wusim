package io.github.xiaowuiot.wusim.engine.motion;

/**
 * 经纬度（WGS-84，和终端 GNSS 模块输出的一样）。
 */
public record LatLng(double lat, double lng) {

    public LatLng {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw new IllegalArgumentException("经纬度超出范围：" + lat + "," + lng);
        }
    }

    @Override
    public String toString() {
        return String.format("%.6f,%.6f", lat, lng);
    }
}
