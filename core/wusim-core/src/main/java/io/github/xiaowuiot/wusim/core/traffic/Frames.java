package io.github.xiaowuiot.wusim.core.traffic;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 日志表「摘要」列要的几个数，直接从字节里取，不走完整解码（每秒几千条也不费事）。
 * 返回结构化的值，界面按当前语言拼成文字。
 */
final class Frames {

    private Frames() {
    }

    /** 去掉首尾 7E 并反转义 */
    static byte[] unescape(byte[] wire) {
        int from = 0;
        int to = wire.length;
        while (from < to && (wire[from] & 0xFF) == 0x7E) {
            from++;
        }
        while (to > from && (wire[to - 1] & 0xFF) == 0x7E) {
            to--;
        }
        byte[] out = new byte[to - from];
        int n = 0;
        for (int i = from; i < to; i++) {
            int b = wire[i] & 0xFF;
            if (b == 0x7D && i + 1 < to) {
                int c = wire[++i] & 0xFF;
                out[n++] = (byte) (c == 0x02 ? 0x7E : c == 0x01 ? 0x7D : c);
            } else {
                out[n++] = (byte) b;
            }
        }
        return n == out.length ? out : java.util.Arrays.copyOf(out, n);
    }

    /** 32960 命令名 */
    static String gbName(int cmd) {
        return switch (cmd) {
            case 0x01 -> "车辆登入";
            case 0x02 -> "实时信息上报";
            case 0x03 -> "补发信息上报";
            case 0x04 -> "车辆登出";
            case 0x05 -> "平台登入";
            case 0x06 -> "平台登出";
            case 0x07 -> "心跳";
            case 0x08 -> "终端校时";
            default -> "32960 命令 " + String.format("0x%02X", cmd);
        };
    }

    static Map<String, Object> summary(int msgId, byte[] u, boolean v19) {
        int attr = (u[2] & 0xFF) << 8 | u[3] & 0xFF;
        int body = (v19 ? 17 : 12) + ((attr >> 13 & 1) == 1 ? 4 : 0);
        int end = u.length - 1;
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            switch (msgId) {
                case 0x0200 -> location(u, body, end, m);
                case 0x0201, 0x0500 -> {
                    if (end - body >= 2) {
                        m.put("replySerial", u16(u, body));
                    }
                    location(u, body + 2, end, m);
                }
                case 0x0104, 0x0302, 0x0700, 0x0805 -> {
                    // 应答类消息：开头 2 字节是应答流水号（算终端应答耗时用）
                    if (end - body >= 2) {
                        m.put("replySerial", u16(u, body));
                    }
                }
                case 0x0001, 0x8001 -> {
                    if (end - body >= 5) {
                        m.put("replySerial", u16(u, body));
                        m.put("replyId", String.format("0x%04X", u16(u, body + 2)));
                        m.put("result", u[body + 4] & 0xFF);
                    }
                }
                case 0x8100 -> {
                    if (end - body >= 3) {
                        m.put("replySerial", u16(u, body));
                        m.put("result", u[body + 2] & 0xFF);
                        if (end - body > 3) {
                            m.put("authCode", new String(u, body + 3, end - body - 3, java.nio.charset.Charset.forName("GBK")).trim());
                        }
                    }
                }
                case 0x0704 -> {
                    if (end - body >= 3) {
                        m.put("count", u16(u, body));
                        m.put("blind", (u[body + 2] & 0xFF) == 1);
                    }
                }
                case 0x0100 -> {
                    // 车牌在最后
                    int fixed = v19 ? 2 + 2 + 11 + 30 + 30 + 1 : 2 + 2 + 5 + 20 + 7 + 1;
                    if (end - body > fixed) {
                        m.put("plate", new String(u, body + fixed, end - body - fixed, java.nio.charset.Charset.forName("GBK")).trim());
                    }
                }
                default -> {
                }
            }
        } catch (RuntimeException e) {
            // 报文不完整就不出摘要
            m.clear();
        }
        return m;
    }

    private static void location(byte[] u, int at, int end, Map<String, Object> m) {
        if (end - at < 28) {
            return;
        }
        long alarm = u32(u, at);
        long status = u32(u, at + 4);
        double lat = u32(u, at + 8) / 1e6 * ((status >> 2 & 1) == 1 ? -1 : 1);
        double lng = u32(u, at + 12) / 1e6 * ((status >> 3 & 1) == 1 ? -1 : 1);
        m.put("lat", lat);
        m.put("lng", lng);
        m.put("speed", u16(u, at + 18) / 10.0);
        if (alarm != 0) {
            m.put("alarm", alarm);
        }
    }

    private static int u16(byte[] u, int at) {
        return (u[at] & 0xFF) << 8 | u[at + 1] & 0xFF;
    }

    private static long u32(byte[] u, int at) {
        return (long) u16(u, at) << 16 | u16(u, at + 2);
    }
}
