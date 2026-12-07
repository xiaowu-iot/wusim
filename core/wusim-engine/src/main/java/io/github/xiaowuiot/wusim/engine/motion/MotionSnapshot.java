package io.github.xiaowuiot.wusim.engine.motion;

/**
 * 某一时刻的车辆状态，不可变，可以安全地交给别的线程（推流、拍照）读。
 *
 * @param position          位置
 * @param speedKmh          车速
 * @param heading           方向，正北为 0 顺时针 0~359
 * @param mileageKm         总里程
 * @param fuelLiters        油量
 * @param accOn             ACC 是否打开
 * @param phase             行驶 / 等待（红灯、怠速、热车） / 熄火停车
 * @param continuousDriving 连续驾驶秒数（休息够 20 分钟才清零）
 * @param routeName         所在路线
 */
public record MotionSnapshot(LatLng position, double speedKmh, int heading, double mileageKm, double fuelLiters,
                             boolean accOn, VehicleMotion.Phase phase, long continuousDriving, String routeName) {

    public boolean moving() {
        return speedKmh > 0.5;
    }
}
