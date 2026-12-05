package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;

import java.time.LocalDateTime;
import java.util.random.RandomGenerator;

/**
 * 新能源车的动力电池和电机：行驶时 SOC 按里程下降，熄火停车且电量低于 40% 时直流快充到 90%（没充完车不走）；
 * 电压、电流、温度、单体电压跟着工况变。
 * SOC 低于 20% 报一级"SOC 低"报警（通用报警标志 bit4）。
 * <p>
 * 不是线程安全的，只在所属车辆的线程里用。
 */
public final class BatteryModel {

    /** 每公里耗电占电池容量的百分比：60 kWh 电池、百公里 15 kWh */
    static final double SOC_PER_KM = 0.25;
    /** 熄火停车时低于这个电量就去充电 */
    static final double CHARGE_BELOW = 40;
    /** 充到这个电量拔枪 */
    static final double CHARGE_TARGET = 90;
    /** 直流快充每分钟充多少：60 kWh 电池、36 kW 左右 */
    static final double CHARGE_PER_MINUTE = 1.0;
    static final int CELLS = 96;
    static final int REPORTED_CELLS = 12;
    static final int PROBES = 8;
    private static final int SOC_LOW_ALARM_BIT = 4;

    private final RandomGenerator random;
    private double soc;
    private boolean charging;
    private double lastMileage = -1;

    public BatteryModel(RandomGenerator random) {
        this.random = random;
        this.soc = 45 + random.nextDouble() * 50;
    }

    /**
     * 按车况推进 seconds 秒，生成一条实时数据
     */
    public Gb32960.Realtime next(MotionSnapshot s, double seconds, LocalDateTime time) {
        double km = lastMileage < 0 ? 0 : Math.max(0, s.mileageKm() - lastMileage);
        lastMileage = s.mileageKm();
        if (s.moving()) {
            charging = false;
            soc = Math.max(3, soc - km * SOC_PER_KM);
        } else if (!s.accOn() && (charging || soc < CHARGE_BELOW)) {
            soc = Math.min(CHARGE_TARGET, soc + seconds / 60.0 * CHARGE_PER_MINUTE);
            charging = soc < CHARGE_TARGET;
        } else {
            charging = false;
        }
        double speed = s.speedKmh();
        Gb32960.Realtime d = new Gb32960.Realtime();
        d.time = time;
        d.vehicleStatus = s.accOn() || charging ? 1 : 2;
        d.chargeStatus = charging ? 1 : 3;
        d.runMode = 1;
        d.speed = Math.round(speed * 10) / 10.0;
        d.mileage = Math.round(s.mileageKm() * 10) / 10.0;
        d.soc = (int) Math.round(soc);
        d.voltage = Math.round((330 + soc * 0.7 + noise(1.5)) * 10) / 10.0;
        d.current = charging ? -Math.round((97 + noise(3)) * 10) / 10.0 : Math.round((speed * 1.2 + 2 + noise(2)) * 10) / 10.0;
        d.dcdc = 1;
        // 挡位：0x0E 自动 D 挡，0x0F 自动 P 挡
        d.gear = s.moving() ? 0x0E : 0x0F;
        d.insulation = 5000 + random.nextInt(500);
        d.accelerator = s.moving() ? 5 + random.nextInt(35) : 0;
        d.brake = s.moving() ? 0 : 1;

        Gb32960.Motor m = new Gb32960.Motor();
        m.seq = 1;
        // 电机状态：1 耗电 2 发电 3 关闭 4 准备
        m.status = s.moving() ? 1 : s.accOn() ? 4 : 3;
        m.controllerTemp = 30 + (int) (speed / 4);
        m.rpm = (int) (speed * 85);
        m.torque = s.moving() ? Math.round((40 + random.nextDouble() * 160) * 10) / 10.0 : 0;
        m.temp = 35 + (int) (speed / 3);
        m.voltage = d.voltage;
        m.current = Math.max(0, d.current);
        d.motors.add(m);

        d.located = true;
        d.lat = s.position().lat();
        d.lng = s.position().lng();

        double cell = d.voltage / CELLS;
        for (int i = 0; i < REPORTED_CELLS; i++) {
            d.cellVoltages.add(Math.round((cell + noise(0.008)) * 1000) / 1000.0);
        }
        int base = 24 + (int) (Math.abs(d.current) / 10);
        for (int i = 0; i < PROBES; i++) {
            d.probeTemps.add(base + random.nextInt(4));
        }
        d.maxCellVoltage = d.cellVoltages.stream().mapToDouble(Double::doubleValue).max().orElse(cell);
        d.minCellVoltage = d.cellVoltages.stream().mapToDouble(Double::doubleValue).min().orElse(cell);
        d.maxTemp = d.probeTemps.stream().mapToInt(Integer::intValue).max().orElse(base);
        d.minTemp = d.probeTemps.stream().mapToInt(Integer::intValue).min().orElse(base);
        if (soc < 20) {
            d.alarmLevel = 1;
            d.alarmFlags = 1L << SOC_LOW_ALARM_BIT;
        }
        return d;
    }

    private double noise(double amplitude) {
        return (random.nextDouble() * 2 - 1) * amplitude;
    }

    public double soc() {
        return soc;
    }

    public boolean charging() {
        return charging;
    }

    /**
     * 还要充多少秒才到拔枪电量
     */
    public double secondsToFull() {
        return Math.max(0, CHARGE_TARGET - soc) / CHARGE_PER_MINUTE * 60;
    }

    /**
     * 接着上次运行的电量
     */
    public void restore(double value) {
        soc = Math.clamp(value, 0, 100);
    }
}
