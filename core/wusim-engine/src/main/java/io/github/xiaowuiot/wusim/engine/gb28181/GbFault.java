package io.github.xiaowuiot.wusim.engine.gb28181;

import java.util.Locale;

/**
 * 国标设备的异常开关：故意做错，测平台怎么处理
 */
public enum GbFault {
    /** 注册用错的密码（平台应回 403 或一直 401） */
    WRONG_PASSWORD("wrong-password"),
    /** 注册到期也不刷新（平台到期后应判离线） */
    NO_REFRESH("no-refresh"),
    /** 不发心跳（平台超时后应判离线） */
    NO_KEEPALIVE("no-keepalive"),
    /** 目录应答少发最后一包（平台应能处理不完整的目录） */
    CATALOG_DROP("catalog-drop"),
    /** 点播应答 200 后不推流（平台应在收流超时后 BYE） */
    NO_STREAM("no-stream"),
    /** 推几秒后停（不发 BYE） */
    STREAM_BREAK("stream-break"),
    /** 用错的 SSRC 推流 */
    WRONG_SSRC("wrong-ssrc"),
    /** 点播回 486 Busy Here */
    REJECT_INVITE("reject-invite");

    private final String key;

    GbFault(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static GbFault parse(String s) {
        String k = s == null ? "" : s.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        for (GbFault f : values()) {
            if (f.key.equals(k)) {
                return f;
            }
        }
        throw new IllegalArgumentException("没有这个异常开关：" + s);
    }
}
