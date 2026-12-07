package io.github.xiaowuiot.wusim.engine.motion;

import java.util.Locale;
import java.util.Optional;

/**
 * 车辆要跨次运行保留的状态：在哪条路线的哪个位置、朝哪个方向、总里程、剩余能量。
 * 模拟器重启后车从上次停下的地方接着开，里程接着涨，平台上的轨迹和里程统计不会因为重启跳回原点。
 *
 * @param route         路线名
 * @param offset        沿路线的位置（米）
 * @param direction     1 顺着拐点顺序，-1 反过来
 * @param mileageMeters 总里程（米）
 * @param energy        燃油车是油量（升），新能源车是 SOC（%）
 */
public record VehicleState(String route, double offset, int direction, double mileageMeters, double energy) {

    public VehicleState withEnergy(double value) {
        return new VehicleState(route, offset, direction, mileageMeters, value);
    }

    /**
     * 存档里的一行：路线名|位置|方向|里程|能量（路线名里不会有竖线，行程文件就是用它分隔的）
     */
    public String encode() {
        return String.format(Locale.ROOT, "%s|%.1f|%d|%.1f|%.2f", route, offset, direction, mileageMeters, energy);
    }

    /**
     * 解析不了（旧版本、手改坏了）就当没有存档
     */
    public static Optional<VehicleState> decode(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String[] p = text.split("\\|");
        if (p.length != 5) {
            return Optional.empty();
        }
        try {
            return Optional.of(new VehicleState(p[0], Double.parseDouble(p[1]), Integer.parseInt(p[2]),
                    Double.parseDouble(p[3]), Double.parseDouble(p[4])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
