package io.github.xiaowuiot.wusim.engine.safety;

import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.AdasAlarm;
import io.github.xiaowuiot.protocol.adas.AlarmMark;
import io.github.xiaowuiot.protocol.adas.Dialect;
import io.github.xiaowuiot.protocol.adas.DsmAlarm;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * 主动安全报警（苏标）：行驶中按平均间隔随机产生 ADAS / DSM 报警，挂在那一条 0x0200 的附加信息 0x64 / 0x65 上，
 * 带报警标识号和附件数。报警记下来，等平台下发 0x9208 时按报警标识号找回来，上传附件。
 * <p>
 * 间隔服从指数分布，只按行驶时间（车速 ≥ 10 km/h）计：停着的车不报，停车再开也不会一起步就补一条。
 * 报警类型跟着车况走：车道偏离只在 55 km/h 以上（LDW 的工作车速），行人碰撞在城市车速下，
 * 疲劳驾驶的权重随连续驾驶时间上升。不是线程安全的，只在所属终端的线程里用。
 */
public final class SafetyAlarmGenerator {

    /** 每次报警的附件数：报警前、报警时、报警后各一张照片 */
    public static final int ATTACHMENTS = 3;
    /** 低于这个车速不产生（停着的车不会前向碰撞） */
    static final double MIN_SPEED_KMH = 10;
    /** 最多记多少个等平台要附件的报警：平台不要的话，旧的自然淘汰 */
    private static final int MAX_PENDING = 32;

    private final String terminalId;
    private final double meanMillis;
    private final RandomGenerator random;
    private final Map<String, SafetyAlarm> pending = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SafetyAlarm> eldest) {
            return size() > MAX_PENDING;
        }
    };
    private long alarmId;
    /** 离下一次报警还要开多少毫秒 */
    private double budget;
    private long lastAt = -1;
    private boolean lastMoving;

    /**
     * @param terminalId 报警标识号里的终端 ID（苏标 7 字节）
     * @param mean       平均间隔（行驶时间）
     */
    public SafetyAlarmGenerator(String terminalId, Duration mean, RandomGenerator random) {
        this.terminalId = terminalId;
        this.meanMillis = Math.max(1000, mean.toMillis());
        this.random = random;
        this.budget = nextGap();
        ActiveSafetyExtension.register();
    }

    /**
     * 行驶时间攒够了就产生一个报警，挂到这条位置上
     *
     * @param s 车况：车速、连续驾驶时间决定报警类型
     * @return 产生的报警
     */
    public Optional<SafetyAlarm> maybeAttach(Location location, MotionSnapshot s, long nowMillis) {
        boolean moving = s.speedKmh() >= MIN_SPEED_KMH;
        if (lastAt >= 0 && moving && lastMoving) {
            budget -= nowMillis - lastAt;
        }
        lastAt = nowMillis;
        lastMoving = moving;
        if (!moving || budget > 0) {
            return Optional.empty();
        }
        budget = nextGap();
        return Optional.of(attach(location, s));
    }

    private SafetyAlarm attach(Location location, MotionSnapshot s) {
        int speed = (int) Math.round(s.speedKmh());
        AlarmMark mark = new AlarmMark(Dialect.JIANGSU, terminalId, location.getTime(), 0, ATTACHMENTS);
        int level = random.nextInt(10) < 3 ? 2 : 1;
        Kind kind = pick(speed, s.continuousDriving() / 3600.0);
        SafetyAlarm alarm;
        int extraId;
        if (kind.adas) {
            alarm = new AdasAlarm().front(Math.max(0, speed - 5 - random.nextInt(20)), 5 + random.nextInt(15))
                    .base(++alarmId, SafetyAlarm.FLAG_NONE, kind.type, level, speed, location.getLatitude(), location.getLongitude(),
                            location.getTime(), mark);
            extraId = ActiveSafetyExtension.EXTRA_ADAS;
        } else {
            alarm = new DsmAlarm().fatigue(kind == Kind.FATIGUE ? 4 + random.nextInt(6) : 0)
                    .base(++alarmId, SafetyAlarm.FLAG_NONE, kind.type, level, speed, location.getLatitude(), location.getLongitude(),
                            location.getTime(), mark);
            extraId = ActiveSafetyExtension.EXTRA_DSM;
        }
        location.putExtra(extraId, alarm);
        pending.put(mark.key(), alarm);
        return alarm;
    }

    /**
     * 按车况加权抽一种报警
     */
    private Kind pick(int speed, double drivingHours) {
        double total = 0;
        for (Kind k : Kind.values()) {
            total += k.weight(speed, drivingHours);
        }
        double r = random.nextDouble() * total;
        for (Kind k : Kind.values()) {
            r -= k.weight(speed, drivingHours);
            if (r < 0) {
                return k;
            }
        }
        return Kind.DISTRACTION;
    }

    /**
     * 平台 0x9208 要附件：按报警标识号取回报警，取过的不再保留
     */
    public Optional<SafetyAlarm> take(AlarmMark mark) {
        return Optional.ofNullable(pending.remove(mark.key()));
    }

    private double nextGap() {
        // 指数分布，最短不低于平均值的 1/10，避免连着两条
        return Math.max(meanMillis / 10, -Math.log(1 - random.nextDouble()) * meanMillis);
    }

    /**
     * 报警类型、适用车速和基础权重。权重大致按真实车队里各类报警的比例：车距过近、分神最多，行人碰撞、驾驶员异常最少
     */
    private enum Kind {
        FORWARD_COLLISION(true, AdasAlarm.FORWARD_COLLISION, 1, 30, 999),
        LANE_DEPARTURE(true, AdasAlarm.LANE_DEPARTURE, 2, 55, 999),
        HEADWAY(true, AdasAlarm.HEADWAY, 2, 30, 999),
        PEDESTRIAN_COLLISION(true, AdasAlarm.PEDESTRIAN_COLLISION, 1, 10, 50),
        FREQUENT_LANE_CHANGE(true, AdasAlarm.FREQUENT_LANE_CHANGE, 0.5, 40, 999),
        FATIGUE(false, DsmAlarm.FATIGUE, 0.4, 10, 999),
        PHONE_CALL(false, DsmAlarm.PHONE_CALL, 1, 10, 999),
        SMOKING(false, DsmAlarm.SMOKING, 0.6, 10, 999),
        DISTRACTION(false, DsmAlarm.DISTRACTION, 2, 10, 999),
        DRIVER_ABNORMAL(false, DsmAlarm.DRIVER_ABNORMAL, 0.2, 10, 999);

        final boolean adas;
        final int type;
        final double base;
        final int minKmh;
        final int maxKmh;

        Kind(boolean adas, int type, double base, int minKmh, int maxKmh) {
            this.adas = adas;
            this.type = type;
            this.base = base;
            this.minKmh = minKmh;
            this.maxKmh = maxKmh;
        }

        double weight(int speed, double drivingHours) {
            if (speed < minKmh || speed > maxKmh) {
                return 0;
            }
            // 疲劳：连续开一小时权重翻几倍，开三小时以上很容易报
            return this == FATIGUE ? base * (1 + 2 * drivingHours * drivingHours) : base;
        }
    }
}
