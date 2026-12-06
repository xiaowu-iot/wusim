package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.io.ByteArrayOutputStream;

/**
 * 放在管道最前面（紧挨着网络），把每一帧收发的原始字节交给 {@link EngineListener}，不改动数据。
 * <ul>
 *   <li>发出去的：经过帧编码器之后，已经是转义好、带首尾 7E 的完整一帧；</li>
 *   <li>收进来的：网络上一段一段到达，这里按 7E 自己切成帧（半包、粘包都能处理）。</li>
 * </ul>
 */
final class WireTap extends ChannelDuplexHandler {

    static final String NAME = "wireTap";
    private static final int FLAG = 0x7E;
    private static final int MAX_FRAME = 64 * 1024;

    private final String phone;
    private final EngineListener listener;
    private final ByteArrayOutputStream current = new ByteArrayOutputStream(256);
    private boolean inFrame;

    WireTap(String phone, EngineListener listener) {
        this.phone = phone;
        this.listener = listener;
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (msg instanceof ByteBuf b && b.isReadable()) {
            byte[] bytes = new byte[b.readableBytes()];
            b.getBytes(b.readerIndex(), bytes);
            emit(EngineListener.Direction.UP, bytes);
        }
        super.write(ctx, msg, promise);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (msg instanceof ByteBuf b) {
            for (int i = b.readerIndex(); i < b.writerIndex(); i++) {
                accept(b.getUnsignedByte(i));
            }
        }
        super.channelRead(ctx, msg);
    }

    private void accept(int v) {
        if (v == FLAG) {
            if (!inFrame || current.size() == 1) {
                // 帧开始；连续两个 7E 时前一个是上一帧的结尾残留，从这个重新开始
                current.reset();
                current.write(v);
                inFrame = true;
            } else {
                current.write(v);
                emit(EngineListener.Direction.DOWN, current.toByteArray());
                current.reset();
                inFrame = false;
            }
            return;
        }
        if (inFrame) {
            if (current.size() >= MAX_FRAME) {
                // 一直等不到结尾，丢掉重来
                current.reset();
                inFrame = false;
                return;
            }
            current.write(v);
        }
    }

    private void emit(EngineListener.Direction d, byte[] bytes) {
        try {
            listener.frame(phone, d, bytes);
        } catch (RuntimeException ignored) {
            // 监听方出错不能影响收发
        }
    }
}
