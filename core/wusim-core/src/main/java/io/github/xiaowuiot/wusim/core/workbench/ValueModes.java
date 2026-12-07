package io.github.xiaowuiot.wusim.core.workbench;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 字段取值方式：随机、自增。变量（${phone} 这类）是界面直接把值写成 ${...}，在 {@link Workbench} 里替换，不在这里。
 * <ul>
 *   <li>{@code {mode: random, min, max, scale}}：每次生成在 [min, max] 里取一个，scale 是小数位数；</li>
 *   <li>{@code {mode: inc, start, step, max}}：每台设备、每个字段各自计数，发送一次走一步，超过 max 回到 start。</li>
 * </ul>
 * 字段路径用点分隔，列表下标是数字：{@code speed}、{@code extras.0.value}、{@code items.1.lat}。
 */
final class ValueModes {

    /** 自增的当前值：消息/设备/字段路径 → 下一次要用的值 */
    private static final Map<String, BigDecimal> COUNTERS = new ConcurrentHashMap<>();

    private ValueModes() {
    }

    /**
     * @param scope   计数的范围（消息 ID + 设备），同一个字段不同设备各自计数
     * @param advance 自增是否往前走（预览时不走）
     */
    static void apply(Map<String, Object> values, String path, JsonNode spec, String scope, boolean advance) {
        String mode = spec.path("mode").asText("");
        Object value;
        switch (mode) {
            case "random" -> {
                double min = spec.path("min").asDouble(0);
                double max = spec.path("max").asDouble(min);
                if (max < min) {
                    double t = min;
                    min = max;
                    max = t;
                }
                int scale = Math.max(0, Math.min(6, spec.path("scale").asInt(0)));
                double r = min + ThreadLocalRandom.current().nextDouble() * (max - min);
                BigDecimal d = BigDecimal.valueOf(r).setScale(scale, RoundingMode.HALF_UP);
                value = scale == 0 ? (Object) d.longValue() : (Object) d.doubleValue();
            }
            case "inc" -> {
                BigDecimal start = new BigDecimal(spec.path("start").asText("0"));
                BigDecimal step = new BigDecimal(spec.path("step").asText("1"));
                String maxText = spec.path("max").asText("");
                String key = scope + "/" + path;
                BigDecimal cur = COUNTERS.getOrDefault(key, start);
                if (!maxText.isBlank() && cur.compareTo(new BigDecimal(maxText)) > 0) {
                    cur = start;
                }
                if (advance) {
                    COUNTERS.put(key, cur.add(step));
                }
                value = cur.scale() <= 0 ? (Object) cur.longValue() : (Object) cur.doubleValue();
            }
            default -> {
                return;
            }
        }
        set(values, path, value);
    }

    /** 自增计数清零（换了起始值时界面调） */
    static void reset(String prefix) {
        COUNTERS.keySet().removeIf(k -> k.startsWith(prefix));
    }

    @SuppressWarnings("unchecked")
    private static void set(Map<String, Object> root, String path, Object value) {
        String[] parts = path.split("\\.");
        Object cur = root;
        for (int i = 0; i < parts.length - 1; i++) {
            cur = child(cur, parts[i]);
            if (cur == null) {
                return;
            }
        }
        String last = parts[parts.length - 1];
        if (cur instanceof Map<?, ?> m) {
            ((Map<String, Object>) m).put(last, value);
        } else if (cur instanceof List<?> l && last.matches("\\d+") && Integer.parseInt(last) < l.size()) {
            ((List<Object>) l).set(Integer.parseInt(last), value);
        }
    }

    private static Object child(Object cur, String key) {
        if (cur instanceof Map<?, ?> m) {
            return m.get(key);
        }
        if (cur instanceof List<?> l && key.matches("\\d+") && Integer.parseInt(key) < l.size()) {
            return l.get(Integer.parseInt(key));
        }
        return null;
    }
}
