package io.github.xiaowuiot.wusim.engine.stats;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * 全局计数。几千台车在不同线程里同时累加，计数器用 LongAdder（分段累加，没有 CAS 争用），在线数这类有增有减的量用 AtomicInteger。
 */
public final class SimulatorStats {

    /** 808 在线（鉴权成功）的车 */
    public final AtomicInteger online = new AtomicInteger();
    /** 32960 已登入的车 */
    public final AtomicInteger gbOnline = new AtomicInteger();
    /** 正在推的 1078 流（实时、回放、对讲） */
    public final AtomicInteger streams = new AtomicInteger();

    /** 发出的 808 消息（分包按包计） */
    public final LongAdder sent = new LongAdder();
    /** 位置汇报 0x0200 + 批量补传里的位置 */
    public final LongAdder locations = new LongAdder();
    /** 收到的平台指令（0x8xxx / 0x9xxx，不含通用应答和注册应答） */
    public final LongAdder commands = new LongAdder();
    /** 注册成功次数 */
    public final LongAdder registered = new LongAdder();
    /** 鉴权失败次数 */
    public final LongAdder authFailures = new LongAdder();
    /** 重连次数 */
    public final LongAdder reconnects = new LongAdder();
    /** 主动安全报警 */
    public final LongAdder safetyAlarms = new LongAdder();
    /** 上传完成的报警附件 */
    public final LongAdder attachments = new LongAdder();
    /** 上传的照片 */
    public final LongAdder photos = new LongAdder();
    /** 32960 发出的帧 */
    public final LongAdder gbSent = new LongAdder();
    /** 推流发出的字节 */
    public final LongAdder mediaBytes = new LongAdder();

    public Snapshot snapshot() {
        return new Snapshot(online.get(), gbOnline.get(), streams.get(), sent.sum(), locations.sum(), commands.sum(),
                registered.sum(), authFailures.sum(), reconnects.sum(), safetyAlarms.sum(), attachments.sum(),
                photos.sum(), gbSent.sum(), mediaBytes.sum());
    }

    /**
     * 某一时刻的计数，用来算两次之间的增量
     */
    public record Snapshot(int online, int gbOnline, int streams, long sent, long locations, long commands,
                           long registered, long authFailures, long reconnects, long safetyAlarms, long attachments,
                           long photos, long gbSent, long mediaBytes) {
    }
}
