package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Flags;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;

/**
 * 终端自己判断的报警位（0x0200 的报警标志），判断依据是终端参数：限速、超速持续时间、连续驾驶阈值。
 * <p>
 * 两种清除方式和标准一致：超速、疲劳这类"条件解除就清"的每次重新算；
 * 紧急报警这类"平台确认后才清"的锁存，收到 0x8203 再清（见 {@link Jt808Flags#CONFIRM_REQUIRED}）；
 * 平台一直不确认时司机可以自己复位报警按钮。
 */
public final class AlarmState {

    public static final int EMERGENCY = 0;
    public static final int OVERSPEED = 1;
    public static final int FATIGUE = 2;
    public static final int OVERSPEED_WARNING = 13;
    public static final int FATIGUE_WARNING = 14;
    public static final int AREA = 20;

    private long latched;
    private long overspeedSince = -1;
    private long current;

    /**
     * 按当前车况和参数算出这一刻的报警标志
     */
    public long evaluate(MotionSnapshot s, TerminalSettings settings, long nowMillis) {
        long alarm = latched;
        double max = settings.maxSpeed();
        if (s.speedKmh() > max) {
            if (overspeedSince < 0) {
                overspeedSince = nowMillis;
            }
            // 超过限速还要持续一段时间才算超速，瞬间冲一下不报
            alarm |= nowMillis - overspeedSince >= settings.overspeedDuration().toMillis() ? bit(OVERSPEED) : bit(OVERSPEED_WARNING);
        } else {
            overspeedSince = -1;
            if (s.speedKmh() > max - settings.overspeedWarningDiff()) {
                alarm |= bit(OVERSPEED_WARNING);
            }
        }
        long limit = settings.continuousDrivingLimit().toSeconds();
        if (s.continuousDriving() >= limit) {
            alarm |= bit(FATIGUE);
        } else if (s.continuousDriving() >= limit - settings.fatigueWarningDiff().toSeconds()) {
            alarm |= bit(FATIGUE_WARNING);
        }
        current = alarm;
        return alarm;
    }

    /**
     * 司机按下紧急报警按钮
     */
    public void pressEmergency() {
        latched |= bit(EMERGENCY);
    }

    /**
     * 司机复位紧急报警按钮（平台一直没有确认）
     */
    public void releaseEmergency() {
        latched &= ~bit(EMERGENCY);
    }

    /**
     * 平台 0x8203 人工确认：只有需要确认才清除的那几位会被清掉
     *
     * @return 清除后还剩的锁存报警
     */
    public long confirm(long types) {
        latched &= ~(types & Jt808Flags.CONFIRM_REQUIRED);
        return latched;
    }

    public boolean isOverspeed() {
        return (current & bit(OVERSPEED)) != 0;
    }

    public boolean isSet(int bit) {
        return (current & bit(bit)) != 0;
    }

    public long latched() {
        return latched;
    }

    public static long bit(int n) {
        return 1L << n;
    }
}
