package io.github.xiaowuiot.wusim.engine.stats;

import java.io.PrintStream;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/**
 * 每隔一段时间往控制台打一行汇总。直接写标准输出而不走日志：--quiet 压测时日志级别是 warn，汇总行仍然要看得到。
 */
public final class StatsReporter implements AutoCloseable {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final SimulatorStats stats;
    private final int jt808Total;
    private final int gbTotal;
    private final Duration interval;
    private final PrintStream out;
    private final Thread thread;
    private SimulatorStats.Snapshot last;
    private long lastAt = System.currentTimeMillis();

    public StatsReporter(SimulatorStats stats, int jt808Total, int gbTotal, Duration interval, PrintStream out) {
        this.stats = stats;
        this.jt808Total = jt808Total;
        this.gbTotal = gbTotal;
        this.interval = interval;
        this.out = out;
        this.last = stats.snapshot();
        this.thread = Thread.ofVirtual().name("stats").unstarted(this::loop);
    }

    public StatsReporter start() {
        thread.start();
        return this;
    }

    private void loop() {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(interval);
                out.println(line());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 一行汇总：累计值 + 这个周期的增量，压测时看增量就知道吞吐
     */
    public synchronized String line() {
        SimulatorStats.Snapshot now = stats.snapshot();
        SimulatorStats.Snapshot prev = last;
        long at = System.currentTimeMillis();
        // 按实际间隔算速率：停止时补打的最后一行离上一行不到一个周期
        double seconds = Math.max(0.001, (at - lastAt) / 1000.0);
        last = now;
        lastAt = at;
        StringBuilder sb = new StringBuilder();
        sb.append(LocalTime.now().format(TIME)).append(" [汇总]");
        if (jt808Total > 0) {
            sb.append(" 在线 ").append(now.online()).append('/').append(jt808Total)
                    .append(" | 发送 ").append(now.sent()).append(" 条（").append(String.format("%.0f", (now.sent() - prev.sent()) / seconds))
                    .append(" 条/秒）")
                    .append(" | 位置 ").append(now.locations())
                    .append(" | 收到指令 ").append(now.commands())
                    .append(" | 视频 ").append(now.streams()).append(" 路");
            if (now.safetyAlarms() > 0) {
                sb.append(" | 主动安全 ").append(now.safetyAlarms()).append(" 次 / 附件 ").append(now.attachments());
            }
            if (now.reconnects() > 0 || now.authFailures() > 0) {
                sb.append(" | 重连 ").append(now.reconnects()).append(" / 鉴权失败 ").append(now.authFailures());
            }
        }
        if (gbTotal > 0) {
            sb.append(" | 32960 在线 ").append(now.gbOnline()).append('/').append(gbTotal).append("，发送 ").append(now.gbSent());
        }
        return sb.toString();
    }

    @Override
    public void close() {
        thread.interrupt();
    }
}
