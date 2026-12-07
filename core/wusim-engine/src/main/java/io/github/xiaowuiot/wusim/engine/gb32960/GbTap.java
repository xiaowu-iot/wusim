package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.io.ByteArrayOutputStream;

/**
 * 32960 连接的旁路，和 808 的 WireTap 一样放在管道最前面，把每一帧收发交给 {@link EngineListener}。
 * <p>
 * 收进来的按帧头切：## 命令(1) 应答(1) VIN(17) 加密(1) 长度(2) 数据 校验(1)，头 24 字节。
 */
final class GbTap extends ChannelDuplexHandler {

    static final String NAME = "gbTap";
    private static final int HEAD = 24;
    private static final int MAX_FRAME = 65 * 1024;

    private final String vin;
    private final EngineListener listener;
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream(256);

    GbTap(String vin, EngineListener listener) {
        this.vin = vin;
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
            byte[] bytes = new byte[b.readableBytes()];
            b.getBytes(b.readerIndex(), bytes);
            accept(bytes);
        }
        super.channelRead(ctx, msg);
    }

    /** 包级可见，测试直接喂 */
    void accept(byte[] bytes) {
        buf.write(bytes, 0, bytes.length);
        byte[] all = buf.toByteArray();
        int pos = 0;
        while (true) {
            // 找帧头 ##
            while (pos + 1 < all.length && !(all[pos] == 0x23 && all[pos + 1] == 0x23)) {
                pos++;
            }
            if (all.length - pos < HEAD) {
                break;
            }
            int len = (all[pos + 22] & 0xFF) << 8 | all[pos + 23] & 0xFF;
            int total = HEAD + len + 1;
            if (total > MAX_FRAME) {
                pos += 2;
                continue;
            }
            if (all.length - pos < total) {
                break;
            }
            byte[] frame = new byte[total];
            System.arraycopy(all, pos, frame, 0, total);
            emit(EngineListener.Direction.DOWN, frame);
            pos += total;
        }
        buf.reset();
        if (pos < all.length) {
            buf.write(all, pos, all.length - pos);
        }
    }

    private void emit(EngineListener.Direction d, byte[] bytes) {
        try {
            listener.frame(vin, d, bytes);
        } catch (RuntimeException ignored) {
            // 监听方出错不能影响收发
        }
    }
}
