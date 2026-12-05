package io.github.xiaowuiot.wusim.engine.support;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 存在数据目录里的键值表（鉴权码、车辆状态），跨次运行保留。
 * <p>
 * 读写都走内存，落盘是后台按间隔批量做的：几千台车同时更新时，不能每改一个值就同步写一次文件。
 * 写文件先写临时文件再原子替换，进程被杀也不会留下写了一半的文件。线程安全。
 */
@Slf4j
public final class PersistentMap implements AutoCloseable {

    private final Path file;
    private final String header;
    private final String what;
    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final Thread flusher;

    /**
     * @param header 文件开头的注释（不带 #）
     * @param what   日志里怎么称呼这些数据
     */
    public PersistentMap(Path file, String header, String what, Duration flushInterval) {
        this.file = file;
        this.header = header;
        this.what = what;
        load();
        this.flusher = Thread.ofVirtual().name("flusher-" + file.getFileName()).start(() -> flushLoop(flushInterval));
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            p.load(r);
            p.forEach((k, v) -> values.put(k.toString(), v.toString()));
            log.info("读取{} {} 条：{}", what, values.size(), file.toAbsolutePath());
        } catch (IOException e) {
            log.warn("读取{}文件 {} 失败，按没有处理：{}", what, file, e.toString());
        }
    }

    public String get(String key) {
        return values.get(key);
    }

    public void put(String key, String value) {
        if (!value.equals(values.put(key, value))) {
            dirty.set(true);
        }
    }

    public void remove(String key) {
        if (values.remove(key) != null) {
            dirty.set(true);
        }
    }

    public Path file() {
        return file;
    }

    private void flushLoop(Duration interval) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(interval);
                flush();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 有改动才写
     */
    public void flush() {
        if (!dirty.getAndSet(false)) {
            return;
        }
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                w.write("# " + header + "\n");
                for (Map.Entry<String, String> e : new TreeMap<>(values).entrySet()) {
                    w.write(e.getKey() + "=" + e.getValue() + "\n");
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            dirty.set(true);
            log.warn("保存{}失败，稍后重试：{}", what, e.toString());
        }
    }

    @Override
    public void close() {
        flusher.interrupt();
        flush();
    }
}
