package io.github.xiaowuiot.wusim.core.traffic;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 收发统计：各消息上行、下行条数；应答耗时——
 * <ul>
 *   <li>平台应答：终端发的消息 → 平台回带「应答流水号」的消息（0x8001 / 0x8100）；</li>
 *   <li>终端应答：平台下发的指令 → 终端回带应答流水号的消息（0x0001、0x0104、0x0201……）。</li>
 * </ul>
 * 测平台的处理速度、测终端（模拟器自己）的应答都靠它。
 */
public final class TrafficStats implements Traffic.Sink {

    private static final long PENDING_TTL = 60_000;
    private static final int MAX_PENDING = 200_000;

    private final Map<String, long[]> counts = new TreeMap<>();
    private final Map<String, String> names = new LinkedHashMap<>();
    /** 「终端号|方向|流水号」→ 发出时间，等对方应答 */
    private final LinkedHashMap<String, Long> pending = new LinkedHashMap<>();
    private final Latency platform = new Latency();
    private final Latency terminal = new Latency();

    private static final class Latency {
        long count;
        long sum;
        long max;

        void add(long ms) {
            count++;
            sum += ms;
            max = Math.max(max, ms);
        }

        Map<String, Object> view() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("count", count);
            m.put("avgMs", count == 0 ? 0 : Math.round(sum * 10.0 / count) / 10.0);
            m.put("maxMs", max);
            return m;
        }
    }

    @Override
    public synchronized void onBatch(List<Traffic.Entry> frames, List<Traffic.StatusEvent> statuses) {
        for (Traffic.Entry e : frames) {
            if (e.msgId.isEmpty()) {
                continue;
            }
            long[] c = counts.computeIfAbsent(e.msgId, k -> new long[2]);
            c["up".equals(e.dir) ? 0 : 1]++;
            names.putIfAbsent(e.msgId, e.name);
            Object rs = e.sum.get("replySerial");
            if (rs instanceof Number n) {
                Long sentAt = pending.remove(e.phone + "|" + ("up".equals(e.dir) ? "down" : "up") + "|" + n.intValue());
                if (sentAt != null) {
                    ("up".equals(e.dir) ? terminal : platform).add(Math.max(0, e.time - sentAt));
                }
            } else if (e.serial >= 0) {
                pending.put(e.phone + "|" + e.dir + "|" + e.serial, e.time);
            }
        }
        prune(System.currentTimeMillis());
    }

    private void prune(long now) {
        Iterator<Map.Entry<String, Long>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> x = it.next();
            if (pending.size() > MAX_PENDING || now - x.getValue() > PENDING_TTL) {
                it.remove();
            } else {
                break;
            }
        }
    }

    public synchronized Map<String, Object> view() {
        List<Map<String, Object>> list = new ArrayList<>();
        counts.forEach((id, c) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("msgId", id);
            m.put("name", names.get(id));
            m.put("up", c[0]);
            m.put("down", c[1]);
            list.add(m);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("messages", list);
        m.put("platformLatency", platform.view());
        m.put("terminalLatency", terminal.view());
        return m;
    }

    public synchronized void clear() {
        counts.clear();
        pending.clear();
        platform.count = platform.sum = platform.max = 0;
        terminal.count = terminal.sum = terminal.max = 0;
    }
}
