package io.github.xiaowuiot.wusim.engine.support;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 808、1078、32960 报文里的时间都是 GMT+8，不能用本机时区：模拟器不一定跑在东八区的机器上。
 */
public final class BeijingTime {

    public static final ZoneOffset OFFSET = ZoneOffset.ofHours(8);

    private BeijingTime() {
    }

    /**
     * 精确到秒（BCD 时间只有秒）
     */
    public static LocalDateTime now() {
        return LocalDateTime.now(OFFSET).withNano(0);
    }
}
