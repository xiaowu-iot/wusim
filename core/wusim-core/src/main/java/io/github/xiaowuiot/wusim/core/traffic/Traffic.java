package io.github.xiaowuiot.wusim.core.traffic;

import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.netty.buffer.Unpooled;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 收发日志：引擎的回调只往队列里放（IO 线程里不做任何解析），每 200 毫秒一批取出来：
 * 解出消息 ID、流水号、校验、摘要，放进环形缓冲（默认 10 万条），交给设备管理更新计数，再整批推给界面。
 */
public final class Traffic implements EngineListener, AutoCloseable {

    /** 一条收发记录 */
    public static final class Entry {
        public final long id;
        public final long time;
        public final String phone;
        /** up 终端 → 平台，down 平台 → 终端 */
        public final String dir;
        /** jt808、gb32960 或 gb28181 */
        public final String protocol;
        public final String msgId;
        public final String name;
        public final int serial;
        public final int length;
        /** ok / checksum（校验错）/ short（太短，不是完整的帧） */
        public final String state;
        public final Map<String, Object> sum;
        final byte[] wire;

        Entry(long id, long time, String phone, boolean up, byte[] wire) {
            this.id = id;
            this.time = time;
            this.phone = phone;
            this.dir = up ? "up" : "down";
            this.wire = wire;
            this.length = wire.length;
            if (io.github.xiaowuiot.wusim.core.gb.SipText.isSip(wire)) {
                // GB/T 28181：SIP 文本，消息 ID 是方法名或状态码
                io.github.xiaowuiot.wusim.core.gb.SipText.Summary s = io.github.xiaowuiot.wusim.core.gb.SipText.summarize(wire);
                this.protocol = "gb28181";
                this.msgId = s.msgId();
                this.name = s.name();
                this.serial = -1;
                this.state = "ok";
                Map<String, Object> m = new LinkedHashMap<>();
                if (s.cseq() != null) {
                    m.put("cseq", s.cseq());
                }
                this.sum = m;
                return;
            }
            if (wire.length >= 25 && wire[0] == 0x23 && wire[1] == 0x23) {
                // 32960：## 命令 应答 VIN(17) 加密 长度(2) 数据 校验
                this.protocol = "gb32960";
                int cmd = wire[2] & 0xFF;
                this.msgId = String.format("0x%02X", cmd);
                this.name = Frames.gbName(cmd);
                this.serial = -1;
                int bcc = 0;
                for (int i = 2; i < wire.length - 1; i++) {
                    bcc ^= wire[i];
                }
                this.state = (bcc & 0xFF) == (wire[wire.length - 1] & 0xFF) ? "ok" : "checksum";
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("response", String.format("0x%02X", wire[3] & 0xFF));
                this.sum = m;
                return;
            }
            this.protocol = "jt808";
            byte[] u = Frames.unescape(wire);
            if (u.length < 13) {
                this.msgId = "";
                this.name = "";
                this.serial = -1;
                this.state = "short";
                this.sum = Map.of();
                return;
            }
            int mid = (u[0] & 0xFF) << 8 | u[1] & 0xFF;
            this.msgId = String.format("0x%04X", mid);
            this.name = MessageId.name(mid);
            boolean v19 = (u[2] >> 6 & 1) == 1;
            int serialAt = v19 ? 15 : 10;
            this.serial = (u[serialAt] & 0xFF) << 8 | u[serialAt + 1] & 0xFF;
            boolean ok = Checksums.bcc(Unpooled.wrappedBuffer(u), 0, u.length - 1) == (u[u.length - 1] & 0xFF);
            this.state = ok ? "ok" : "checksum";
            this.sum = Frames.summary(mid, u, v19);
        }

        public String hex() {
            return HexFormat.ofDelimiter(" ").withUpperCase().formatHex(wire);
        }

        public byte[] wire() {
            return wire.clone();
        }

        public boolean problem() {
            return !"ok".equals(state);
        }
    }

    /** 一次状态变化 */
    public record StatusEvent(long time, String phone, Status status, String detail) {
    }

    /** 取出来的一批，交给设备管理和界面 */
    public interface Sink {
        void onBatch(List<Entry> frames, List<StatusEvent> statuses);
    }

    private record FrameEvent(long time, String phone, boolean up, byte[] wire) {
    }

    private static final int MAX_PENDING = 200_000;
    /** 一批最多推给界面多少条，太快时界面只需要看到最新的 */
    private static final int MAX_PUSH = 500;

    private final Entry[] ring;
    private long nextId = 1;
    /** 清空之后，比这个小的 id 都不算 */
    private long floor = 1;
    private final ConcurrentLinkedQueue<Object> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingSize = new AtomicInteger();
    private final AtomicInteger dropped = new AtomicInteger();
    private final ScheduledExecutorService drainer;
    private final List<Sink> sinks = new ArrayList<>();
    private final Consumer<Map<String, ?>> push;

    /**
     * @param capacity 环形缓冲大小
     * @param push     推给界面（{type: logs, items: [...]}）
     */
    public Traffic(int capacity, Consumer<Map<String, ?>> push) {
        this.ring = new Entry[capacity];
        this.push = push;
        this.drainer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "traffic");
            t.setDaemon(true);
            return t;
        });
        drainer.scheduleWithFixedDelay(this::drainSafely, 200, 200, TimeUnit.MILLISECONDS);
    }

    public void addSink(Sink s) {
        synchronized (sinks) {
            sinks.add(s);
        }
    }

    // ================================================================ 引擎回调（IO 线程）

    @Override
    public void frame(String phone, Direction direction, byte[] wire) {
        if (pendingSize.incrementAndGet() > MAX_PENDING) {
            pendingSize.decrementAndGet();
            dropped.incrementAndGet();
            return;
        }
        pending.add(new FrameEvent(System.currentTimeMillis(), phone, direction == Direction.UP, wire));
    }

    @Override
    public void status(String phone, Status status, String detail) {
        // 状态不丢
        pendingSize.incrementAndGet();
        pending.add(new StatusEvent(System.currentTimeMillis(), phone, status, detail));
    }

    // ================================================================ 批处理

    private void drainSafely() {
        try {
            drain();
        } catch (RuntimeException e) {
            io.github.xiaowuiot.wusim.core.Core.log("处理收发日志出错：" + e);
        }
    }

    /** 测试里直接调 */
    public void drain() {
        List<Entry> frames = new ArrayList<>();
        List<StatusEvent> statuses = new ArrayList<>();
        Object o;
        while ((o = pending.poll()) != null) {
            pendingSize.decrementAndGet();
            if (o instanceof FrameEvent f) {
                Entry e;
                synchronized (ring) {
                    e = new Entry(nextId++, f.time(), f.phone(), f.up(), f.wire());
                    ring[(int) (e.id % ring.length)] = e;
                }
                frames.add(e);
            } else if (o instanceof StatusEvent s) {
                statuses.add(s);
            }
        }
        if (frames.isEmpty() && statuses.isEmpty()) {
            return;
        }
        List<Sink> copy;
        synchronized (sinks) {
            copy = new ArrayList<>(sinks);
        }
        for (Sink s : copy) {
            s.onBatch(frames, statuses);
        }
        if (!frames.isEmpty()) {
            List<Entry> items = frames.size() > MAX_PUSH ? frames.subList(frames.size() - MAX_PUSH, frames.size()) : frames;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "logs");
            m.put("items", items);
            m.put("skipped", frames.size() - items.size());
            m.put("dropped", dropped.getAndSet(0));
            push.accept(m);
        }
    }

    // ================================================================ 查询

    public Optional<Entry> get(long id) {
        synchronized (ring) {
            if (id < floor || id >= nextId || id <= nextId - 1 - ring.length) {
                return Optional.empty();
            }
            Entry e = ring[(int) (id % ring.length)];
            return e != null && e.id == id ? Optional.of(e) : Optional.empty();
        }
    }

    /**
     * 从新到旧找最多 limit 条满足条件的，返回时按从旧到新排
     */
    public List<Entry> query(Predicate<Entry> filter, int limit) {
        List<Entry> out = new ArrayList<>();
        synchronized (ring) {
            long last = nextId - 1;
            long first = Math.max(floor, last - ring.length + 1);
            for (long id = last; id >= first && out.size() < limit; id--) {
                Entry e = ring[(int) (id % ring.length)];
                if (e != null && e.id == id && filter.test(e)) {
                    out.add(e);
                }
            }
        }
        Collections.reverse(out);
        return out;
    }

    /** 缓冲里现在有多少条 */
    public long size() {
        synchronized (ring) {
            return Math.min(nextId - floor, ring.length);
        }
    }

    public void clear() {
        synchronized (ring) {
            java.util.Arrays.fill(ring, null);
            floor = nextId;
        }
    }

    @Override
    public void close() {
        drainer.shutdownNow();
    }
}
