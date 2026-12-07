package io.github.xiaowuiot.wusim.core.traffic;

import io.github.xiaowuiot.wusim.core.Core;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 收发日志按天写盘：{@code data/logs/traffic-20261207.log}，一行一帧：时间 终端号 方向 消息ID 十六进制。
 * 超过保留天数的旧文件在换天和启动时删掉。
 */
public final class TrafficFile implements Traffic.Sink, AutoCloseable {

    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final Path dir;
    private volatile boolean enabled = true;
    private volatile int retentionDays = 7;
    private LocalDate day;
    private BufferedWriter out;

    public TrafficFile(Path logsDir) {
        this.dir = logsDir;
    }

    public synchronized void configure(boolean enabled, int retentionDays) {
        this.enabled = enabled;
        this.retentionDays = retentionDays;
        if (!enabled) {
            closeWriter();
        }
        cleanup(LocalDate.now());
    }

    @Override
    public synchronized void onBatch(List<Traffic.Entry> frames, List<Traffic.StatusEvent> statuses) {
        if (!enabled || frames.isEmpty()) {
            return;
        }
        try {
            ZoneId z = ZoneId.systemDefault();
            for (Traffic.Entry e : frames) {
                LocalDate d = LocalDate.ofInstant(Instant.ofEpochMilli(e.time), z);
                if (!d.equals(day)) {
                    roll(d);
                }
                out.write(TIME.format(Instant.ofEpochMilli(e.time).atZone(z)) + " " + e.phone + " " + e.dir + " "
                        + e.msgId + " " + e.hex().replace(" ", ""));
                out.newLine();
            }
            out.flush();
        } catch (IOException ex) {
            Core.log("写收发日志失败：" + ex.getMessage());
            closeWriter();
        }
    }

    private void roll(LocalDate d) throws IOException {
        closeWriter();
        Files.createDirectories(dir);
        out = Files.newBufferedWriter(dir.resolve("traffic-" + DAY.format(d) + ".log"), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        day = d;
        cleanup(d);
    }

    private void cleanup(LocalDate today) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        LocalDate keepFrom = today.minusDays(retentionDays - 1L);
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "traffic-*.log")) {
            for (Path p : ds) {
                String n = p.getFileName().toString();
                try {
                    LocalDate d = LocalDate.parse(n.substring(8, 16), DAY);
                    if (d.isBefore(keepFrom)) {
                        Files.deleteIfExists(p);
                    }
                } catch (RuntimeException ignored) {
                    // 不是我们的文件名格式，不动
                }
            }
        } catch (IOException e) {
            Core.log("清理旧收发日志失败：" + e.getMessage());
        }
    }

    private void closeWriter() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException ignored) {
                // 关不掉也无所谓
            }
            out = null;
            day = null;
        }
    }

    @Override
    public synchronized void close() {
        closeWriter();
    }
}
