package io.github.xiaowuiot.wusim.engine.motion;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 路线表：内置的深圳路线从资源文件读，也可以用 {@code --routes} 指定自己的文件。格式：
 * <pre>
 * # 注释
 * route 路线名
 * limits 0:60 57:100 230:60      可选：从第几个点开始、限速多少 km/h，不写按 60
 * polyline 编码后的点串          Google 折线编码、6 位小数精度（OSRM 的 polyline6）
 * 纬度,经度                      也可以逐行写点，和 polyline 二选一或者混用，按出现顺序拼接
 * </pre>
 * 坐标都是 WGS-84。内置文件由 {@code tools/generate-routes.mjs} 调 OSRM 生成，沿真实道路；换城市就换行程重新生成。
 */
public final class RouteBook {

    public static final String DEFAULT_RESOURCE = "/routes/shenzhen.routes";

    private final List<Polyline> routes;

    public RouteBook(List<Polyline> routes) {
        if (routes.isEmpty()) {
            throw new IllegalArgumentException("没有路线");
        }
        this.routes = List.copyOf(routes);
    }

    /**
     * 内置的深圳路线
     */
    public static RouteBook load() {
        try (InputStream in = RouteBook.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("找不到路线资源 " + DEFAULT_RESOURCE);
            }
            return parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)).lines().toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 自己的路线文件
     */
    public static RouteBook load(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("找不到路线文件 " + file.toAbsolutePath());
        }
        try {
            return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalArgumentException("读取路线文件 " + file + " 失败：" + e.getMessage(), e);
        }
    }

    static RouteBook parse(List<String> lines) {
        List<Polyline> list = new ArrayList<>();
        Builder current = null;
        int lineNo = 0;
        for (String raw : lines) {
            lineNo++;
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("route ")) {
                if (current != null) {
                    list.add(current.build());
                }
                current = new Builder(line.substring(6).strip());
                continue;
            }
            if (current == null) {
                throw new IllegalArgumentException("第 " + lineNo + " 行：前面要先写 route 路线名");
            }
            try {
                if (line.startsWith("limits ")) {
                    current.limits(line.substring(7).strip());
                } else if (line.startsWith("polyline ")) {
                    current.points.addAll(decodePolyline6(line.substring(9).strip()));
                } else {
                    String[] p = line.split(",");
                    current.points.add(new LatLng(Double.parseDouble(p[0].strip()), Double.parseDouble(p[1].strip())));
                }
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("第 " + lineNo + " 行格式不对（应为 limits、polyline 或 纬度,经度）：" + line, e);
            }
        }
        if (current != null) {
            list.add(current.build());
        }
        return new RouteBook(list);
    }

    /**
     * Google 折线编码，精度 1e-6：每个值是和上一个点的差值，zigzag 后按 5 位一组、每组加 63 变成可打印字符
     */
    static List<LatLng> decodePolyline6(String text) {
        List<LatLng> out = new ArrayList<>();
        long lat = 0;
        long lng = 0;
        int[] cursor = {0};
        while (cursor[0] < text.length()) {
            lat += nextValue(text, cursor);
            lng += nextValue(text, cursor);
            out.add(new LatLng(lat / 1e6, lng / 1e6));
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("空的 polyline");
        }
        return out;
    }

    private static long nextValue(String text, int[] cursor) {
        long result = 0;
        int shift = 0;
        int b;
        do {
            if (cursor[0] >= text.length()) {
                throw new IllegalArgumentException("polyline 在第 " + cursor[0] + " 个字符处截断");
            }
            b = text.charAt(cursor[0]++) - 63;
            result |= (long) (b & 0x1f) << shift;
            shift += 5;
        } while (b >= 0x20);
        return (result & 1) != 0 ? ~(result >> 1) : result >> 1;
    }

    public List<Polyline> routes() {
        return routes;
    }

    /**
     * 所有路线的总长（米）
     */
    public double totalLength() {
        return routes.stream().mapToDouble(Polyline::length).sum();
    }

    /**
     * 第 n 台车（从 1 开始）用哪条路线：轮流分配，车多时每条路上都有车
     */
    public Polyline routeFor(int vehicleNo) {
        return routes.get((vehicleNo - 1) % routes.size());
    }

    /**
     * 一条路线解析到一半的状态：点和限速分界
     */
    private static final class Builder {

        private final String name;
        private final List<LatLng> points = new ArrayList<>();
        /** 限速分界：[从第几个点开始, 限速 km/h] */
        private final List<double[]> limits = new ArrayList<>();

        Builder(String name) {
            this.name = name;
        }

        void limits(String text) {
            for (String part : text.split("\\s+")) {
                String[] kv = part.split(":");
                int from = Integer.parseInt(kv[0]);
                double kmh = Double.parseDouble(kv[1]);
                if (from < 0 || kmh <= 0 || (!limits.isEmpty() && from <= limits.getLast()[0])) {
                    throw new IllegalArgumentException("限速分界要从小到大、限速大于 0：" + part);
                }
                limits.add(new double[]{from, kmh});
            }
        }

        Polyline build() {
            if (limits.isEmpty()) {
                return new Polyline(name, points);
            }
            double[] perSegment = new double[Math.max(0, points.size() - 1)];
            int k = 0;
            for (int seg = 0; seg < perSegment.length; seg++) {
                while (k + 1 < limits.size() && limits.get(k + 1)[0] <= seg) {
                    k++;
                }
                // 第一个分界之前的路段沿用第一个限速
                perSegment[seg] = limits.get(k)[1];
            }
            return new Polyline(name, points, perSegment);
        }
    }
}
