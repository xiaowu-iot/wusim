package io.github.xiaowuiot.wusim.engine.config;

import io.github.xiaowuiot.wusim.engine.fault.FaultPlan;
import io.github.xiaowuiot.wusim.engine.fault.FaultTiming;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 模拟器的全部运行参数，由 {@link OptionParser} 从命令行解析出来，构造后不可变。
 *
 * @param server            808 接入地址
 * @param count             808 车辆数
 * @param startPhone        起始终端号（手机号），后面的车依次加 1
 * @param versionMode       808 协议版本
 * @param plateProvince     车牌前两位（省份简称 + 发牌机关代号）
 * @param reportInterval    行驶时位置上报间隔（ACC 关时自动放大 3 倍）
 * @param heartbeatInterval 心跳间隔
 * @param faults            故障场景分配
 * @param faultTiming       故障场景节奏
 * @param activeSafety      是否产生主动安全报警
 * @param safetyInterval    每台车主动安全报警的平均间隔（只在行驶中产生）
 * @param video             是否响应 1078 音视频指令
 * @param gbCount           GB/T 32960 车辆数
 * @param gbServer          32960 接入地址
 * @param gbInterval        32960 实时数据上报间隔
 * @param dataDir           数据目录：鉴权码、车辆状态等需要跨次运行保留的东西
 * @param routesFile        自己的路线文件，null 表示用内置的深圳路线
 * @param logLevel          日志详细程度
 * @param rampPerSecond     每秒最多新建多少条连接，避免几千台车同一时刻冲向平台
 * @param duration          运行多久后自动退出，0 表示一直运行
 * @param statsInterval     汇总行的打印间隔
 * @param ioThreads         Netty IO 线程数，0 表示 CPU 核数 × 2（Netty 的默认值）
 */
public record SimulatorOptions(
        ServerAddress server,
        int count,
        long startPhone,
        VersionMode versionMode,
        String plateProvince,
        Duration reportInterval,
        Duration heartbeatInterval,
        FaultPlan faults,
        FaultTiming faultTiming,
        boolean activeSafety,
        Duration safetyInterval,
        boolean video,
        int gbCount,
        ServerAddress gbServer,
        Duration gbInterval,
        Path dataDir,
        Path routesFile,
        LogLevel logLevel,
        int rampPerSecond,
        Duration duration,
        Duration statsInterval,
        int ioThreads) {

    public static final int DEFAULT_JT808_PORT = 7808;
    public static final int DEFAULT_GB32960_PORT = 7814;

    public SimulatorOptions {
        if (count < 0 || gbCount < 0) {
            throw new IllegalArgumentException("车辆数不能是负数");
        }
        if (count == 0 && gbCount == 0) {
            throw new IllegalArgumentException("808 和 32960 的车辆数不能都是 0");
        }
        if (startPhone <= 0 || String.valueOf(startPhone + Math.max(0, count - 1)).length() > 20) {
            throw new IllegalArgumentException("起始终端号不合法：" + startPhone);
        }
        if (versionMode != VersionMode.V2019 && String.valueOf(startPhone + Math.max(0, count - 1)).length() > 12) {
            // 2011 / 2013 版消息头里手机号只有 6 字节 BCD
            throw new IllegalArgumentException("2011 / 2013 版的终端号最多 12 位，起始终端号 " + startPhone + " 太长");
        }
        if (reportInterval.isNegative() || reportInterval.isZero() || heartbeatInterval.isNegative() || heartbeatInterval.isZero()) {
            throw new IllegalArgumentException("上报间隔和心跳间隔必须大于 0");
        }
        if (rampPerSecond <= 0) {
            throw new IllegalArgumentException("--ramp 必须大于 0");
        }
        plateProvince = plateProvince == null || plateProvince.isBlank() ? "粤B" : plateProvince.trim();
    }

    /**
     * 第 n 台车（从 1 开始）的终端号
     */
    public String phoneOf(int vehicleNo) {
        return String.valueOf(startPhone + vehicleNo - 1);
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 解析命令行时逐项填，最后 {@link #build()} 校验。默认值都在这里
     */
    public static final class Builder {
        ServerAddress server = new ServerAddress("127.0.0.1", DEFAULT_JT808_PORT);
        int count = 20;
        long startPhone = 13800000001L;
        VersionMode versionMode = VersionMode.V2019;
        String plateProvince = "粤B";
        Duration reportInterval = Duration.ofSeconds(10);
        Duration heartbeatInterval = Duration.ofSeconds(30);
        final List<String> faultSpecs = new ArrayList<>();
        boolean noFaults;
        FaultTiming faultTiming = FaultTiming.defaults();
        boolean activeSafety = true;
        Duration safetyInterval = Duration.ofMinutes(20);
        boolean video = true;
        int gbCount = 0;
        ServerAddress gbServer = new ServerAddress("127.0.0.1", DEFAULT_GB32960_PORT);
        Duration gbInterval = Duration.ofSeconds(10);
        Path dataDir = Path.of("simulator-data");
        Path routesFile;
        LogLevel logLevel = LogLevel.INFO;
        int rampPerSecond = 200;
        Duration duration = Duration.ZERO;
        Duration statsInterval = Duration.ofSeconds(10);
        int ioThreads = 0;

        public Builder server(ServerAddress v) { server = v; return this; }
        public Builder count(int v) { count = v; return this; }
        public Builder startPhone(long v) { startPhone = v; return this; }
        public Builder versionMode(VersionMode v) { versionMode = v; return this; }
        public Builder plateProvince(String v) { plateProvince = v; return this; }
        public Builder reportInterval(Duration v) { reportInterval = v; return this; }
        public Builder heartbeatInterval(Duration v) { heartbeatInterval = v; return this; }
        public Builder fault(String spec) { faultSpecs.add(spec); return this; }
        public Builder noFaults(boolean v) { noFaults = v; return this; }
        public Builder faultTiming(FaultTiming v) { faultTiming = v; return this; }
        public Builder activeSafety(boolean v) { activeSafety = v; return this; }
        public Builder safetyInterval(Duration v) { safetyInterval = v; return this; }
        public Builder video(boolean v) { video = v; return this; }
        public Builder gbCount(int v) { gbCount = v; return this; }
        public Builder gbServer(ServerAddress v) { gbServer = v; return this; }
        public Builder gbInterval(Duration v) { gbInterval = v; return this; }
        public Builder dataDir(Path v) { dataDir = v; return this; }
        public Builder routesFile(Path v) { routesFile = v; return this; }
        public Builder logLevel(LogLevel v) { logLevel = v; return this; }
        public Builder rampPerSecond(int v) { rampPerSecond = v; return this; }
        public Builder duration(Duration v) { duration = v; return this; }
        public Builder statsInterval(Duration v) { statsInterval = v; return this; }
        public Builder ioThreads(int v) { ioThreads = v; return this; }

        public SimulatorOptions build() {
            FaultPlan plan = noFaults ? FaultPlan.none()
                    : faultSpecs.isEmpty() ? FaultPlan.auto(count) : FaultPlan.parse(faultSpecs, count);
            return new SimulatorOptions(server, count, startPhone, versionMode, plateProvince, reportInterval,
                    heartbeatInterval, plan, faultTiming, activeSafety, safetyInterval, video, gbCount, gbServer, gbInterval,
                    dataDir, routesFile, logLevel, rampPerSecond, duration, statsInterval, ioThreads);
        }
    }
}
