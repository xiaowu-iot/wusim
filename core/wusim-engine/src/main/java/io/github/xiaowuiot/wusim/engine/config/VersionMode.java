package io.github.xiaowuiot.wusim.engine.config;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;

/**
 * 模拟终端用哪个版本的 808 协议。混合模式按车号轮流分配 2011 / 2013 / 2019，平台的版本识别逻辑一次都能测到。
 */
public enum VersionMode {

    V2011, V2013, V2019, MIXED;

    private static final Jt808Version[] ROTATION = {Jt808Version.V2019, Jt808Version.V2013, Jt808Version.V2011};

    /**
     * @param vehicleNo 车号，从 1 开始
     */
    public Jt808Version versionOf(int vehicleNo) {
        return switch (this) {
            case V2011 -> Jt808Version.V2011;
            case V2013 -> Jt808Version.V2013;
            case V2019 -> Jt808Version.V2019;
            case MIXED -> ROTATION[(vehicleNo - 1) % ROTATION.length];
        };
    }

    public static VersionMode parse(String text) {
        return switch (text.trim().toLowerCase()) {
            case "2011" -> V2011;
            case "2013" -> V2013;
            case "2019" -> V2019;
            case "mixed", "mix", "混合" -> MIXED;
            default -> throw new IllegalArgumentException("协议版本只能是 2011、2013、2019 或 mixed：" + text);
        };
    }

    public String label() {
        return this == MIXED ? "混合（2019/2013/2011 轮流）" : name().substring(1);
    }
}
