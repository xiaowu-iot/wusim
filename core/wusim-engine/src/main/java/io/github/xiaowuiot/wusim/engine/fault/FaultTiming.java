package io.github.xiaowuiot.wusim.engine.fault;

import java.time.Duration;

/**
 * 故障场景的节奏。默认值兼顾"对着平台看得到"和"数据像真的"：上线后几分钟内每种场景先出现一次，
 * 之后隔得比较开，报警也会自己解除，不会让开了场景的车一直挂着报警。测试里用 {@link #scaled(double)} 整体压缩。
 *
 * @param backfillOnline   补传：在线多久后断网
 * @param backfillOffline  补传：断网多久
 * @param authRetry        鉴权失败：被拒后多久重试
 * @param invalidFixCycle  定位无效：周期
 * @param invalidFixWindow 定位无效：每个周期末尾丢星的时长
 * @param badFrameEvery    坏帧：多久发一帧
 * @param driftEvery       定位漂移：多久漂一次
 * @param overspeedEvery   超速：多久冲一次速
 * @param overspeedBurst   超速：每次持续多久
 * @param fatigueLimit     疲劳驾驶：连续驾驶多久报警（真实终端默认 4 小时，演示压缩）
 * @param fatigueWarning   疲劳驾驶：提前多久预警
 * @param fatigueHold      疲劳驾驶：报警持续多久后司机靠边休息
 * @param fatigueRest      疲劳驾驶：休息多久算休息够（这台车的 0x0059 最小休息时间，演示压缩）
 * @param emergencyEvery   紧急报警：多久按一次
 * @param emergencyHold    紧急报警：平台一直不确认的话，多久后司机自己复位按钮
 * @param offlineAfter     离线不连：上线多久后彻底断开
 * @param clockSkew        时钟偏差：上报时间相对北京时间的偏移
 */
public record FaultTiming(
        Duration backfillOnline,
        Duration backfillOffline,
        Duration authRetry,
        Duration invalidFixCycle,
        Duration invalidFixWindow,
        Duration badFrameEvery,
        Duration driftEvery,
        Duration overspeedEvery,
        Duration overspeedBurst,
        Duration fatigueLimit,
        Duration fatigueWarning,
        Duration fatigueHold,
        Duration fatigueRest,
        Duration emergencyEvery,
        Duration emergencyHold,
        Duration offlineAfter,
        Duration clockSkew) {

    public static FaultTiming defaults() {
        return new FaultTiming(
                Duration.ofMinutes(10), Duration.ofMinutes(1),
                Duration.ofSeconds(30),
                Duration.ofMinutes(10), Duration.ofSeconds(60),
                Duration.ofMinutes(10),
                Duration.ofMinutes(10),
                Duration.ofMinutes(10), Duration.ofSeconds(60),
                Duration.ofMinutes(5), Duration.ofMinutes(1), Duration.ofMinutes(3), Duration.ofMinutes(3),
                Duration.ofMinutes(30), Duration.ofMinutes(3),
                Duration.ofMinutes(2),
                Duration.ofHours(-8));
    }

    /**
     * 所有时长乘以 factor（时钟偏差不变），测试用
     */
    public FaultTiming scaled(double factor) {
        return new FaultTiming(s(backfillOnline, factor), s(backfillOffline, factor), s(authRetry, factor),
                s(invalidFixCycle, factor), s(invalidFixWindow, factor), s(badFrameEvery, factor), s(driftEvery, factor),
                s(overspeedEvery, factor), s(overspeedBurst, factor), s(fatigueLimit, factor), s(fatigueWarning, factor),
                s(fatigueHold, factor), s(fatigueRest, factor), s(emergencyEvery, factor), s(emergencyHold, factor),
                s(offlineAfter, factor), clockSkew);
    }

    private static Duration s(Duration d, double factor) {
        return Duration.ofMillis(Math.max(1, Math.round(d.toMillis() * factor)));
    }
}
