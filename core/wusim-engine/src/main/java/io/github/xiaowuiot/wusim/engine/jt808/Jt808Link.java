package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Jt808Body;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808MessageEncoder;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Subpackages;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 终端到平台的一条 808 连接：组消息头（版本、手机号、流水号）、编码、分包、发送。
 * <p>
 * 线程安全：Channel 的写操作本身线程安全，流水号用原子计数，终端线程、拍照线程、推流线程都可以直接调用。
 * 收到的消息不在这里处理，原样放进终端的收件箱。
 */
@Slf4j
public final class Jt808Link {

    private final Channel channel;
    private final Jt808Version version;
    private final String phone;
    private final String tag;
    private final SimulatorStats stats;
    private final AtomicInteger serial = new AtomicInteger();
    private volatile long lastSentAt;

    public Jt808Link(Channel channel, TerminalProfile profile, SimulatorStats stats) {
        this.channel = channel;
        this.version = profile.version();
        this.phone = profile.phone();
        this.tag = profile.tag();
        this.stats = stats;
        if (version == Jt808Version.V2011) {
            // 平台下发的消息头看不出 2011 还是 2013，解码 0x8108 这类按版本区分的消息体时要知道自己是 2011 版
            Jt808Codecs.setVersion(channel, Jt808Version.V2011);
        }
    }

    /**
     * 连到平台。返回的 future 在虚拟线程里用 get 等待：Netty 自己的 await 用的是 synchronized + wait，
     * 在 JDK 21 上会钉住虚拟线程的载体线程，几千台车一起连的时候会把载体线程耗光
     */
    public static CompletableFuture<Jt808Link> connect(Bootstrap base, ServerAddress server, TerminalProfile profile,
                                                       BlockingQueue<TerminalEvent> inbox, SimulatorStats stats) {
        return connect(base, server, profile, inbox, stats, EngineListener.NONE);
    }

    /**
     * 同上；listener 不是 NONE 时在管道最前面加一个 {@link WireTap}，每一帧收发都报给它
     */
    public static CompletableFuture<Jt808Link> connect(Bootstrap base, ServerAddress server, TerminalProfile profile,
                                                       BlockingQueue<TerminalEvent> inbox, SimulatorStats stats,
                                                       EngineListener listener) {
        CompletableFuture<Jt808Link> result = new CompletableFuture<>();
        Bootstrap b = base.clone().handler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel ch) {
                if (listener != EngineListener.NONE) {
                    ch.pipeline().addLast(WireTap.NAME, new WireTap(profile.phone(), listener));
                }
                Jt808Codecs.addTo(ch.pipeline());
                ch.pipeline().addLast("terminal", new InboxHandler(inbox, profile.tag()));
            }
        });
        b.connect(server.host(), server.port()).addListener(f -> {
            if (f.isSuccess()) {
                result.complete(new Jt808Link(((ChannelFuture) f).channel(), profile, stats));
            } else {
                result.completeExceptionally(f.cause());
            }
        });
        return result;
    }

    public int nextSerial() {
        return serial.getAndIncrement() & 0xFFFF;
    }

    public Jt808Header header(int msgId) {
        return Jt808Header.of(version, phone, msgId, nextSerial());
    }

    /**
     * 发一条消息，返回用掉的流水号
     */
    public int send(int msgId, Object body) {
        Jt808Header h = header(msgId);
        write(new Jt808Message(h, body), true);
        return h.getSerialNo();
    }

    /**
     * 回通用应答 0x0001
     */
    public void reply(Jt808Header request, int result) {
        send(MessageId.TERMINAL_GENERAL_RESPONSE,
                new GeneralResponse(request.getSerialNo(), request.getMsgId(), result));
    }

    /**
     * 消息体超过 1023 字节时自动分包，否则和 {@link #send} 一样。返回发出的各包，平台要求重传时用
     */
    public List<Jt808Message> sendLarge(int msgId, Jt808Body body) {
        List<Jt808Message> packets = Jt808Subpackages.split(Jt808Header.of(version, phone, msgId, 0), body,
                Jt808Subpackages.DEFAULT_PACKET_SIZE, this::nextSerial);
        for (int i = 0; i < packets.size(); i++) {
            write(packets.get(i), i == packets.size() - 1);
        }
        return packets;
    }

    /**
     * 重发之前的某几包（流水号不变）
     */
    public void resend(List<Jt808Message> packets) {
        for (int i = 0; i < packets.size(); i++) {
            write(packets.get(i), i == packets.size() - 1);
        }
    }

    /**
     * 坏帧场景：正常组包，最后的校验码故意改错，再交给帧编码器转义、加 7E 发出去。返回用掉的流水号
     */
    public int sendCorrupted(int msgId, Jt808Body body) {
        Jt808Header h = header(msgId);
        ByteBuf buf = Unpooled.buffer(256);
        Jt808MessageEncoder.encode(new Jt808Message(h, body), buf);
        int last = buf.writerIndex() - 1;
        buf.setByte(last, buf.getByte(last) ^ 0x5A);
        lastSentAt = System.currentTimeMillis();
        stats.sent.increment();
        channel.writeAndFlush(buf);
        return h.getSerialNo();
    }

    private void write(Jt808Message m, boolean flush) {
        if (log.isDebugEnabled()) {
            int id = m.getMsgId();
            log.debug("{} 发送 0x{} {} {}", tag, String.format("%04X", id), MessageId.name(id), m.getBody() == null ? "" : m.getBody());
        }
        lastSentAt = System.currentTimeMillis();
        stats.sent.increment();
        if (flush) {
            channel.writeAndFlush(m, channel.voidPromise());
        } else {
            channel.write(m, channel.voidPromise());
        }
    }

    /**
     * 原样发一帧（调用方给的就是带首尾 7E、转义好的字节）：不经过消息编码和帧编码，直接从管道最前面写出去。
     * 报文工作台「原样发送」「修正后发送」用
     */
    public void sendWire(byte[] frame, EngineListener listener) {
        lastSentAt = System.currentTimeMillis();
        stats.sent.increment();
        // 从第一个处理器的上下文写，只会经过它前面的（没有），不会被帧编码器再转义一次；WireTap 自己也看不到，这里手动报
        channel.pipeline().firstContext().writeAndFlush(Unpooled.wrappedBuffer(frame));
        if (listener != EngineListener.NONE) {
            listener.frame(phone, EngineListener.Direction.UP, frame);
        }
    }

    public long lastSentAt() {
        return lastSentAt;
    }

    public boolean isActive() {
        return channel.isActive();
    }

    public Channel channel() {
        return channel;
    }

    public Jt808Version version() {
        return version;
    }

    public String phone() {
        return phone;
    }

    public void close() {
        channel.close();
    }

    /**
     * 只做一件事：把收到的消息和断开事件放进终端的收件箱。收件箱满了（终端线程卡住了）就丢弃，不能让 IO 线程阻塞
     */
    static final class InboxHandler extends SimpleChannelInboundHandler<Jt808Message> {

        private final BlockingQueue<TerminalEvent> inbox;
        private final String tag;

        InboxHandler(BlockingQueue<TerminalEvent> inbox, String tag) {
            this.inbox = inbox;
            this.tag = tag;
        }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, Jt808Message msg) {
            if (!inbox.offer(new TerminalEvent.Inbound(ctx.channel(), msg))) {
                log.warn("{} 收件箱已满，丢弃 {}", tag, msg.getHeader());
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) {
            // 断开事件不能丢，否则终端线程会一直以为在线
            while (!inbox.offer(new TerminalEvent.Closed(ctx.channel()))) {
                inbox.poll();
            }
            ctx.fireChannelInactive();
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (cause instanceof IOException) {
                log.debug("{} 连接异常：{}", tag, cause.toString());
            } else {
                // 编码出错（字段超长之类）是模拟器自己的问题，必须让人看到
                log.warn("{} 处理报文出错，断开连接：{}", tag, cause.toString());
            }
            ctx.close();
        }
    }
}
