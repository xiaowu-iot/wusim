package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationBatch;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 盲区补报缓存：断网期间的位置先存在终端里，重新上线后用 0x0704（位置数据类型 1：盲区补报）分批传上去。
 * <p>
 * 一批装多少个不是固定数：带主动安全附加信息的位置比普通位置大一倍多，按条数切会超过 1023 字节。
 * 这里按编码后的实际长度装箱，每批消息体不超过 {@link #MAX_BODY} 字节，不用分包。
 */
public final class BlindAreaBuffer {

    /** 留一点余量，部分平台按 1K 整数分配接收缓冲区 */
    static final int MAX_BODY = 1000;
    /** 断网太久时只留最近的，终端的存储也是有限的 */
    static final int DEFAULT_CAPACITY = 5000;
    /** 0x0704 的固定头：数据项个数 WORD + 位置数据类型 BYTE */
    private static final int BATCH_HEADER = 3;

    private final Deque<Location> buffer = new ArrayDeque<>();
    private final int capacity;
    private long dropped;

    public BlindAreaBuffer() {
        this(DEFAULT_CAPACITY);
    }

    public BlindAreaBuffer(int capacity) {
        this.capacity = capacity;
    }

    public void add(Location l) {
        if (buffer.size() >= capacity) {
            buffer.pollFirst();
            dropped++;
        }
        buffer.addLast(l);
    }

    public int size() {
        return buffer.size();
    }

    public boolean isEmpty() {
        return buffer.isEmpty();
    }

    /**
     * 因为容量不够丢掉的最早的位置数
     */
    public long dropped() {
        return dropped;
    }

    /**
     * 取出全部缓存，按时间顺序装成若干条 0x0704 消息体
     */
    public List<LocationBatch> drain(Jt808Version version, String phone) {
        Jt808Header h = Jt808Header.of(version, phone, MessageId.LOCATION_BATCH, 0);
        List<LocationBatch> batches = new ArrayList<>();
        List<Location> current = new ArrayList<>();
        int size = BATCH_HEADER;
        ByteBuf scratch = Unpooled.buffer(256);
        try {
            while (!buffer.isEmpty()) {
                Location l = buffer.pollFirst();
                scratch.clear();
                l.encode(scratch, h);
                // 每项前面有 2 字节的长度
                int itemSize = 2 + scratch.readableBytes();
                if (!current.isEmpty() && size + itemSize > MAX_BODY) {
                    batches.add(new LocationBatch(LocationBatch.TYPE_BLIND_AREA, current));
                    current = new ArrayList<>();
                    size = BATCH_HEADER;
                }
                current.add(l);
                size += itemSize;
            }
        } finally {
            scratch.release();
        }
        if (!current.isEmpty()) {
            batches.add(new LocationBatch(LocationBatch.TYPE_BLIND_AREA, current));
        }
        return batches;
    }
}
