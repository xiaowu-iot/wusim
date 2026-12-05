package io.github.xiaowuiot.wusim.engine.fault;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * 故障场景：真实终端会出的毛病，平台要能识别、展示、报警。每种场景可以按车号单独开启，一台车可以叠加多种。
 */
public enum Fault {

    /** 周期性断网，期间的位置存在终端里，恢复后用 0x0704（盲区补报）批量补传 */
    BACKFILL("backfill", "补传"),
    /** 用错误的鉴权码鉴权，被拒后隔一段时间再试 */
    AUTH_FAIL("auth-fail", "鉴权失败"),
    /** 周期性丢星：状态位"未定位"，经纬度在上一个有效值和 0,0 之间跳 */
    INVALID_FIX("invalid-fix", "定位无效"),
    /** 终端时钟按 UTC 走，上报时间比北京时间慢 8 小时 */
    CLOCK_SKEW("clock-skew", "时钟偏差"),
    /** 周期性发一帧校验码错误的 0x0200 */
    BAD_FRAME("bad-frame", "坏帧"),
    /** 偶尔有一个点跳到一两公里外，下一个点回来 */
    DRIFT("drift", "定位漂移"),
    /** 周期性冲到终端限速以上，终端按自己的限速参数置超速报警位，降回来后清除 */
    OVERSPEED("overspeed", "超速"),
    /** 一直不停车，连续驾驶超过阈值后置疲劳驾驶报警位，报警一段时间后司机靠边休息、报警解除 */
    FATIGUE("fatigue", "疲劳驾驶"),
    /** 周期性按下紧急报警按钮（报警位 bit0），平台 0x8203 确认后清除，一直不确认的话司机过一会儿自己复位 */
    EMERGENCY("emergency", "紧急报警"),
    /** 上线跑一会儿后断开，之后再也不连 */
    OFFLINE("offline", "离线不连");

    private final String cliName;
    private final String label;

    Fault(String cliName, String label) {
        this.cliName = cliName;
        this.label = label;
    }

    public String cliName() {
        return cliName;
    }

    public String label() {
        return label;
    }

    public static Fault parse(String text) {
        String s = text.trim().toLowerCase().replace('_', '-');
        for (Fault f : values()) {
            if (f.cliName.equals(s) || f.label.equals(text.trim())) {
                return f;
            }
        }
        throw new IllegalArgumentException("没有这个故障场景：" + text + "，可选：" + names());
    }

    public static String names() {
        return Arrays.stream(values()).map(Fault::cliName).collect(Collectors.joining("、"));
    }
}
