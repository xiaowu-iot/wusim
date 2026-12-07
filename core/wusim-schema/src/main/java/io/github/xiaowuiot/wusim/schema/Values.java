package io.github.xiaowuiot.wusim.schema;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 从界面传来的表单值里取数。值来自 JSON，同一个字段可能是数字也可能是字符串（输入框），这里统一宽容地转。
 * 填错时抛 {@link IllegalArgumentException}，消息里带字段名，界面直接显示。
 */
public final class Values {

    private final Map<String, Object> map;

    public Values(Map<String, Object> map) {
        this.map = map == null ? Map.of() : map;
    }

    public Map<String, Object> raw() {
        return map;
    }

    public boolean has(String key) {
        Object v = map.get(key);
        return v != null && !(v instanceof String s && s.isBlank());
    }

    public String str(String key, String def) {
        Object v = map.get(key);
        return v == null ? def : String.valueOf(v);
    }

    public long num(String key, long def) {
        Object v = map.get(key);
        if (v == null || v instanceof String s && s.isBlank()) {
            return def;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        try {
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return Long.parseLong(s.substring(2), 16);
            }
            return Math.round(Double.parseDouble(s));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + "：不是数字（" + s + "）");
        }
    }

    public long num(String key, long def, long min, long max) {
        long v = num(key, def);
        if (v < min || v > max) {
            throw new IllegalArgumentException(key + "：超出范围 " + min + " ~ " + max + "（" + v + "）");
        }
        return v;
    }

    public double dbl(String key, double def) {
        Object v = map.get(key);
        if (v == null || v instanceof String s && s.isBlank()) {
            return def;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + "：不是数字（" + v + "）");
        }
    }

    /** 十六进制：允许空格、0x 前缀 */
    public byte[] hex(String key) {
        String s = str(key, "").replaceAll("(?i)0x", "").replaceAll("[\\s,:-]", "");
        if (s.length() % 2 != 0) {
            throw new IllegalArgumentException(key + "：十六进制位数要是偶数");
        }
        try {
            return HexFormat.of().parseHex(s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(key + "：不是十六进制（" + s + "）");
        }
    }

    @SuppressWarnings("unchecked")
    public List<Values> list(String key) {
        Object v = map.get(key);
        if (v == null) {
            return List.of();
        }
        if (!(v instanceof List<?> l)) {
            throw new IllegalArgumentException(key + "：应该是列表");
        }
        return l.stream().map(o -> new Values((Map<String, Object>) o)).toList();
    }
}
