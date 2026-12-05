package io.github.xiaowuiot.wusim.engine.fault;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * 哪台车开哪些故障场景。车号从 1 开始，和终端号的顺序一致。
 * <p>
 * 命令行写法：{@code --fault backfill=2,5-7}，可以写多次；不写时按 {@link #auto(int)} 分配，
 * 1 号车永远正常，2 号车起每台一种场景，方便对着平台逐个看效果。
 */
public final class FaultPlan {

    private final Map<Integer, Set<Fault>> byVehicle;

    private FaultPlan(Map<Integer, Set<Fault>> byVehicle) {
        this.byVehicle = byVehicle;
    }

    public static FaultPlan none() {
        return new FaultPlan(Map.of());
    }

    /**
     * 演示用的默认分配：2 号车开始按枚举顺序每台一种，车不够就少分配几种
     */
    public static FaultPlan auto(int count) {
        Map<Integer, Set<Fault>> map = new TreeMap<>();
        Fault[] all = Fault.values();
        for (int i = 0; i < all.length && i + 2 <= count; i++) {
            map.put(i + 2, EnumSet.of(all[i]));
        }
        return new FaultPlan(map);
    }

    /**
     * @param specs 每项形如 {@code backfill=2,5-7}
     */
    public static FaultPlan parse(Iterable<String> specs, int count) {
        Map<Integer, Set<Fault>> map = new TreeMap<>();
        for (String spec : specs) {
            int eq = spec.indexOf('=');
            if (eq <= 0) {
                throw new IllegalArgumentException("故障场景的格式是 名称=车号列表，比如 backfill=2,5-7：" + spec);
            }
            Fault fault = Fault.parse(spec.substring(0, eq));
            for (int no : parseNumbers(spec.substring(eq + 1), count)) {
                map.computeIfAbsent(no, k -> EnumSet.noneOf(Fault.class)).add(fault);
            }
        }
        return new FaultPlan(map);
    }

    /**
     * {@code 1,3,5-8}；{@code all} 表示全部车
     */
    static Set<Integer> parseNumbers(String text, int count) {
        if (text.trim().equalsIgnoreCase("all")) {
            return IntStream.rangeClosed(1, count).boxed().collect(Collectors.toCollection(TreeSet::new));
        }
        Set<Integer> set = new TreeSet<>();
        for (String part : text.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            int dash = p.indexOf('-');
            int from = Integer.parseInt(dash < 0 ? p : p.substring(0, dash).trim());
            int to = dash < 0 ? from : Integer.parseInt(p.substring(dash + 1).trim());
            if (from < 1 || to > count || from > to) {
                throw new IllegalArgumentException("车号范围 " + p + " 超出 1~" + count);
            }
            for (int i = from; i <= to; i++) {
                set.add(i);
            }
        }
        return set;
    }

    public Set<Fault> faultsOf(int vehicleNo) {
        Set<Fault> s = byVehicle.get(vehicleNo);
        return s == null ? EnumSet.noneOf(Fault.class) : EnumSet.copyOf(s);
    }

    public boolean isEmpty() {
        return byVehicle.isEmpty();
    }

    public Map<Integer, Set<Fault>> asMap() {
        return Collections.unmodifiableMap(byVehicle);
    }

    @Override
    public String toString() {
        if (byVehicle.isEmpty()) {
            return "无";
        }
        return byVehicle.entrySet().stream()
                .map(e -> e.getKey() + " 号车 " + e.getValue().stream().map(Fault::label).collect(Collectors.joining("+")))
                .collect(Collectors.joining("，"));
    }
}
