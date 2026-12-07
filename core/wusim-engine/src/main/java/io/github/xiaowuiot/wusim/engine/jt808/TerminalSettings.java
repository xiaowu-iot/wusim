package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.body.TerminalParams;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 终端参数（0x8103 设置、0x8104 / 0x8106 查询）。平台改了心跳、上报间隔、限速、疲劳驾驶阈值，终端马上按新值工作，
 * 这样平台的"参数设置"功能能看到实际效果，而不只是收到一个成功应答。
 * <p>
 * 参数值的类型和协议库 {@link TerminalParams} 一致：数字用 Long，字符串用 String。
 */
public final class TerminalSettings {

    public static final long HEARTBEAT = TerminalParams.HEARTBEAT_INTERVAL;
    public static final long TCP_TIMEOUT = TerminalParams.TCP_RESPONSE_TIMEOUT;
    public static final long TCP_RETRANSMIT = TerminalParams.TCP_RETRANSMIT_TIMES;
    public static final long SERVER_ADDRESS = TerminalParams.MAIN_SERVER_ADDRESS;
    public static final long SERVER_PORT = TerminalParams.SERVER_TCP_PORT;
    public static final long REPORT_STRATEGY = 0x0020;
    public static final long REPORT_SCHEME = 0x0021;
    public static final long SLEEP_REPORT_INTERVAL = 0x0027;
    public static final long REPORT_INTERVAL = TerminalParams.DEFAULT_REPORT_INTERVAL;
    public static final long MAX_SPEED = TerminalParams.MAX_SPEED;
    public static final long OVERSPEED_DURATION = 0x0056;
    public static final long CONTINUOUS_DRIVING_LIMIT = 0x0057;
    public static final long DAILY_DRIVING_LIMIT = 0x0058;
    public static final long MIN_REST = 0x0059;
    public static final long OVERSPEED_WARNING_DIFF = 0x005B;
    public static final long FATIGUE_WARNING_DIFF = 0x005C;
    public static final long MILEAGE = TerminalParams.MILEAGE;
    public static final long PROVINCE = 0x0081;
    public static final long CITY = 0x0082;
    public static final long PLATE = TerminalParams.PLATE;
    public static final long PLATE_COLOR = TerminalParams.PLATE_COLOR;

    /** 深圳市的行政区划代码：省 44、市 0300 */
    static final long PROVINCE_ID = 44;
    static final long CITY_ID = 300;

    private final Map<Long, Object> params = new LinkedHashMap<>();
    private long reportMillis;

    /**
     * @param fatigueLimit   连续驾驶多久报疲劳（疲劳驾驶场景压缩成几分钟，其他车按国标默认 4 小时）
     * @param fatigueWarning 提前多久预警
     * @param minRest        休息多久算休息够、连续驾驶清零（疲劳驾驶场景压缩，其他车 20 分钟）
     */
    public TerminalSettings(TerminalProfile profile, ServerAddress server, Duration heartbeat, Duration report,
                            Duration fatigueLimit, Duration fatigueWarning, Duration minRest) {
        params.put(HEARTBEAT, heartbeat.toSeconds());
        params.put(TCP_TIMEOUT, 10L);
        params.put(TCP_RETRANSMIT, 3L);
        params.put(SERVER_ADDRESS, server.host());
        params.put(SERVER_PORT, (long) server.port());
        params.put(REPORT_STRATEGY, 0L);
        params.put(REPORT_SCHEME, 0L);
        params.put(SLEEP_REPORT_INTERVAL, Math.max(1, report.toSeconds() * 3));
        params.put(REPORT_INTERVAL, Math.max(1, report.toSeconds()));
        // 轻卡、厢式货车常用的限速：高速上偶尔开快了才会超速，城市道路上不会
        params.put(MAX_SPEED, 100L);
        params.put(OVERSPEED_DURATION, 10L);
        params.put(CONTINUOUS_DRIVING_LIMIT, fatigueLimit.toSeconds());
        params.put(DAILY_DRIVING_LIMIT, 8 * 3600L);
        params.put(MIN_REST, minRest.toSeconds());
        params.put(OVERSPEED_WARNING_DIFF, 50L);
        params.put(FATIGUE_WARNING_DIFF, fatigueWarning.toSeconds());
        params.put(MILEAGE, 0L);
        params.put(PROVINCE, PROVINCE_ID);
        params.put(CITY, CITY_ID);
        params.put(PLATE, profile.plate());
        params.put(PLATE_COLOR, (long) TerminalProfile.PLATE_COLOR_BLUE);
        // 上报间隔可能是亚秒级（测试里用），参数里只能存整秒，实际间隔另外记
        this.reportMillis = report.toMillis();
    }

    /**
     * 平台下发的参数覆盖本地值
     */
    public void apply(Map<Long, Object> changes) {
        params.putAll(changes);
        if (changes.containsKey(REPORT_INTERVAL)) {
            reportMillis = number(REPORT_INTERVAL, 10) * 1000;
        }
    }

    public Map<Long, Object> all() {
        return new LinkedHashMap<>(params);
    }

    /**
     * 0x8106 查询指定参数：没有的参数不返回
     */
    public Map<Long, Object> select(Collection<Long> ids) {
        Map<Long, Object> m = new LinkedHashMap<>();
        for (Long id : ids) {
            Object v = params.get(id);
            if (v != null) {
                m.put(id, v);
            }
        }
        return m;
    }

    public void mileage(double km) {
        params.put(MILEAGE, Math.round(km * 10));
    }

    public Duration heartbeat() {
        return Duration.ofSeconds(Math.max(1, number(HEARTBEAT, 30)));
    }

    /**
     * ACC 开时的上报间隔
     */
    public Duration reportInterval() {
        return Duration.ofMillis(Math.max(100, reportMillis));
    }

    /**
     * ACC 关（休眠）时的上报间隔
     */
    public Duration sleepReportInterval() {
        return Duration.ofMillis(Math.max(reportMillis, number(SLEEP_REPORT_INTERVAL, 30) * 1000));
    }

    public int maxSpeed() {
        return (int) number(MAX_SPEED, 100);
    }

    public Duration overspeedDuration() {
        return Duration.ofSeconds(number(OVERSPEED_DURATION, 10));
    }

    /**
     * 超速预警差值，单位 km/h（参数里是 1/10 km/h）
     */
    public double overspeedWarningDiff() {
        return number(OVERSPEED_WARNING_DIFF, 50) / 10.0;
    }

    public Duration continuousDrivingLimit() {
        return Duration.ofSeconds(number(CONTINUOUS_DRIVING_LIMIT, 4 * 3600));
    }

    public Duration fatigueWarningDiff() {
        return Duration.ofSeconds(number(FATIGUE_WARNING_DIFF, 1800));
    }

    private long number(long id, long fallback) {
        return params.get(id) instanceof Number n ? n.longValue() : fallback;
    }
}
