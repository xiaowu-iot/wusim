package io.github.xiaowuiot.wusim.engine.config;

import io.github.xiaowuiot.wusim.engine.fault.Fault;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 命令行解析。参数不多、没有子命令，自己写比引入 picocli 更轻：打出来的 jar 小，启动也快。
 * <p>
 * 支持 {@code --name value}、{@code --name=value} 和短名 {@code -n 20}；开关类参数不带值。
 * 时长可以写 {@code 10}（秒）、{@code 500ms}、{@code 30s}、{@code 5m}、{@code 1h}。
 */
public final class OptionParser {

    /**
     * 解析结果：要么运行，要么打印帮助后退出
     */
    public sealed interface Result permits Run, Help {
    }

    public record Run(SimulatorOptions options) implements Result {
    }

    public record Help(String text) implements Result {
    }

    /**
     * 一个参数：apply 为 null 的是开关（不带值），由 flag 处理
     */
    private record Spec(String name, String alias, String arg, String help,
                        BiConsumer<SimulatorOptions.Builder, String> apply,
                        Consumer<SimulatorOptions.Builder> flag) {

        boolean isFlag() {
            return flag != null;
        }
    }

    private static final List<Spec> SPECS = List.of(
            value("--server", "-s", "host:port", "808 接入地址，默认 127.0.0.1:7808",
                    (b, v) -> b.server(ServerAddress.parse(v, SimulatorOptions.DEFAULT_JT808_PORT))),
            value("--count", "-n", "N", "808 车辆数，默认 20", (b, v) -> b.count(positiveOrZero(v, "--count"))),
            value("--start-phone", null, "手机号", "起始终端号，后面的车依次加 1，默认 13800000001",
                    (b, v) -> b.startPhone(Long.parseLong(v.trim()))),
            value("--version", "-v", "2011|2013|2019|mixed", "808 协议版本，默认 2019；mixed 按车号轮流",
                    (b, v) -> b.versionMode(VersionMode.parse(v))),
            value("--plate-prefix", null, "前缀", "车牌前缀（省份简称 + 发牌机关），默认 粤B", SimulatorOptions.Builder::plateProvince),
            value("--interval", "-i", "时长", "行驶时位置上报间隔，默认 10s（熄火时自动放大 3 倍）",
                    (b, v) -> b.reportInterval(duration(v))),
            value("--heartbeat", null, "时长", "心跳间隔，默认 30s", (b, v) -> b.heartbeatInterval(duration(v))),
            value("--fault", "-f", "场景=车号", "开启故障场景，可写多次，比如 backfill=2,5-7、overspeed=all；不写时自动分配。可选："
                    + Fault.names(), SimulatorOptions.Builder::fault),
            flag("--no-faults", "所有车都不开故障场景", b -> b.noFaults(true)),
            flag("--no-safety", "不产生主动安全（ADAS / DSM）报警", b -> b.activeSafety(false)),
            value("--safety-interval", null, "时长", "每台车主动安全报警的平均间隔，默认 20m（按行驶时间算，停车时不产生）",
                    (b, v) -> b.safetyInterval(duration(v))),
            flag("--no-video", "不响应 1078 音视频指令", b -> b.video(false)),
            value("--gb-count", null, "N", "GB/T 32960 新能源车数量，默认 0", (b, v) -> b.gbCount(positiveOrZero(v, "--gb-count"))),
            value("--gb-server", null, "host:port", "32960 接入地址，默认 127.0.0.1:7814",
                    (b, v) -> b.gbServer(ServerAddress.parse(v, SimulatorOptions.DEFAULT_GB32960_PORT))),
            value("--gb-interval", null, "时长", "32960 实时数据上报间隔，默认 10s", (b, v) -> b.gbInterval(duration(v))),
            value("--data-dir", "-d", "目录", "数据目录（保存鉴权码、车辆位置和里程），默认 ./simulator-data", (b, v) -> b.dataDir(Path.of(v))),
            value("--routes", null, "文件", "自己的路线文件（格式见 README），默认用内置的深圳路线", (b, v) -> b.routesFile(Path.of(v))),
            value("--log", "-l", "quiet|info|debug", "日志详细程度，默认 info；debug 打印每条报文", (b, v) -> b.logLevel(LogLevel.parse(v))),
            flag("--quiet", "等同 --log quiet，压测时用", b -> b.logLevel(LogLevel.QUIET)),
            flag("--verbose", "等同 --log debug", b -> b.logLevel(LogLevel.DEBUG)),
            value("--ramp", null, "N", "每秒最多新建多少条连接，默认 200", (b, v) -> b.rampPerSecond(positiveOrZero(v, "--ramp"))),
            value("--duration", null, "时长", "运行多久后自动退出，默认一直运行", (b, v) -> b.duration(duration(v))),
            value("--stats-interval", null, "时长", "汇总行的打印间隔，默认 10s", (b, v) -> b.statsInterval(duration(v))),
            value("--io-threads", null, "N", "Netty IO 线程数，默认 CPU 核数 × 2", (b, v) -> b.ioThreads(positiveOrZero(v, "--io-threads"))));

    private static final Map<String, Spec> BY_NAME = new LinkedHashMap<>();

    static {
        for (Spec s : SPECS) {
            BY_NAME.put(s.name(), s);
            if (s.alias() != null) {
                BY_NAME.put(s.alias(), s);
            }
        }
    }

    private OptionParser() {
    }

    /**
     * @throws IllegalArgumentException 参数不认识或值不合法，消息可以直接给用户看
     */
    public static Result parse(String... args) {
        SimulatorOptions.Builder b = SimulatorOptions.builder();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--help") || a.equals("-h") || a.equals("-?")) {
                return new Help(usage());
            }
            String name = a;
            String value = null;
            int eq = a.indexOf('=');
            if (a.startsWith("--") && eq > 0) {
                name = a.substring(0, eq);
                value = a.substring(eq + 1);
            }
            Spec spec = BY_NAME.get(name);
            if (spec == null) {
                throw new IllegalArgumentException("不认识的参数：" + a + "，用 --help 查看用法");
            }
            if (spec.isFlag()) {
                if (value != null) {
                    throw new IllegalArgumentException(spec.name() + " 不需要值");
                }
                spec.flag().accept(b);
                continue;
            }
            if (value == null) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException(spec.name() + " 后面缺少值（" + spec.arg() + "）");
                }
                value = args[++i];
            }
            try {
                spec.apply().accept(b, value);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(spec.name() + " 的值不是数字：" + value);
            }
        }
        return new Run(b.build());
    }

    /**
     * {@code 10} 秒、{@code 500ms}、{@code 30s}、{@code 5m}、{@code 1h}
     */
    public static Duration duration(String text) {
        String s = text.trim().toLowerCase();
        try {
            if (s.endsWith("ms")) {
                return Duration.ofMillis(Long.parseLong(s.substring(0, s.length() - 2)));
            }
            long n = Long.parseLong(s.replaceAll("[smh]$", ""));
            return switch (s.charAt(s.length() - 1)) {
                case 'm' -> Duration.ofMinutes(n);
                case 'h' -> Duration.ofHours(n);
                default -> Duration.ofSeconds(n);
            };
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("时长格式不对：" + text + "（例：10、500ms、30s、5m、1h）");
        }
    }

    public static String usage() {
        StringBuilder sb = new StringBuilder("""
                Wusim 终端模拟器（命令行）：用真实协议连平台，不用真机就能把平台的功能都跑一遍。

                用法：java -jar wusim-core.jar sim [参数]
                示例：java -jar wusim-core.jar sim --server 127.0.0.1:7808 --count 20 --version mixed --gb-count 3

                参数：
                """);
        for (Spec s : SPECS) {
            String left = "  " + (s.alias() != null ? s.alias() + ", " : "    ") + s.name() + (s.isFlag() ? "" : " <" + s.arg() + ">");
            sb.append(String.format("%-46s %s%n", left, s.help()));
        }
        sb.append(String.format("%-46s %s%n", "  -h, --help", "显示本帮助"));
        return sb.toString();
    }

    private static Spec value(String name, String alias, String arg, String help, BiConsumer<SimulatorOptions.Builder, String> apply) {
        return new Spec(name, alias, arg, help, apply, null);
    }

    private static Spec flag(String name, String help, Consumer<SimulatorOptions.Builder> flag) {
        return new Spec(name, null, null, help, null, flag);
    }

    private static int positiveOrZero(String v, String name) {
        int n = Integer.parseInt(v.trim());
        if (n < 0) {
            throw new IllegalArgumentException(name + " 不能是负数：" + v);
        }
        return n;
    }
}
