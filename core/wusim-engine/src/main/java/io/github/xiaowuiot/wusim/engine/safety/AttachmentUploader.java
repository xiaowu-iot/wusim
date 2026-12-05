package io.github.xiaowuiot.wusim.engine.safety;

import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileChunk;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileInfo;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.FileItem;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.Range;
import io.github.xiaowuiot.protocol.adas.AttachmentBodies.UploadResult;
import io.github.xiaowuiot.protocol.adas.FileChunkEncoder;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.util.concurrent.ScheduledFuture;
import lombok.extern.slf4j.Slf4j;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 终端一侧的报警附件上传：收到 0x9208 后另起一条连接到附件服务器，一个文件一个文件地传，传完断开。
 * <pre>
 * 0x1210 附件信息 → 等 0x8001
 * 每个文件：0x1211 文件信息 → 等 0x8001 → 数据帧 × N → 0x1212 上传完成 → 等 0x9212
 *          0x9212 要求补传：只补传列出的那几段，再发 0x1212
 * </pre>
 * 每条连接一个实例，所有回调都在这条连接的 EventLoop 上，状态不需要加锁。
 * 偶尔故意漏发一个数据帧，让附件服务器走一遍"缺口检查 → 0x9212 补传"的流程。
 */
@Slf4j
public final class AttachmentUploader extends SimpleChannelInboundHandler<Jt808Message> {

    /** 每个数据帧带多少字节：比终端常用的 64KB 小，一张照片也会拆成几帧，补传流程才有意义 */
    static final int CHUNK_SIZE = 16 * 1024;
    private static final int MAX_RESEND_ROUNDS = 3;
    private static final long TIMEOUT_SECONDS = 60;

    /**
     * 要上传的一个文件
     */
    public record LocalFile(String name, int type, byte[] data) {
    }

    private final String tag;
    private final String phone;
    private final Jt808Version version;
    private final AttachmentBodies.UploadCommand command;
    private final SafetyAlarm alarm;
    private final List<LocalFile> files;
    private final SimulatorStats stats;
    private boolean dropOneChunk;
    private Channel channel;
    private int serialNo;
    private int current = -1;
    private int resendRounds;
    private ScheduledFuture<?> timeout;
    private final long startNanos = System.nanoTime();

    public AttachmentUploader(String tag, String phone, Jt808Version version, AttachmentBodies.UploadCommand command,
                              SafetyAlarm alarm, List<LocalFile> files, boolean dropOneChunk, SimulatorStats stats) {
        this.tag = tag;
        this.phone = phone;
        this.version = version;
        this.command = command;
        this.alarm = alarm;
        this.files = List.copyOf(files);
        this.dropOneChunk = dropOneChunk;
        this.stats = stats;
    }

    public void start(Bootstrap shared) {
        Bootstrap b = shared.clone().handler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel ch) {
                // 数据帧编码器必须在最前面：编出来的字节不能再经过 808 的转义和加 7E
                ch.pipeline().addLast("fileChunkEncoder", new FileChunkEncoder());
                Jt808Codecs.addTo(ch.pipeline());
                ch.pipeline().addLast("uploader", AttachmentUploader.this);
            }
        });
        b.connect(command.host, command.tcpPort).addListener((ChannelFuture f) -> {
            if (!f.isSuccess()) {
                log.warn("{} 连接附件服务器 {}:{} 失败：{}", tag, command.host, command.tcpPort, f.cause().toString());
            }
        });
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        channel = ctx.channel();
        timeout = ctx.executor().schedule(() -> {
            log.warn("{} 报警 {} 的附件 {} 秒没传完，放弃", tag, command.alarmNo, TIMEOUT_SECONDS);
            ctx.close();
        }, TIMEOUT_SECONDS, TimeUnit.SECONDS);
        List<FileItem> items = files.stream().map(f -> new FileItem(f.name(), f.data().length)).toList();
        log.info("{} 连上附件服务器 {}:{}，报警编号 {}，{} 个附件", tag, command.host, command.tcpPort, command.alarmNo, files.size());
        send(ActiveSafetyExtension.ALARM_ATTACHMENT_INFO, new AttachmentBodies.AlarmAttachmentInfo(
                alarm.getMark().getTerminalId(), alarm.getMark(), command.alarmNo, 0, items));
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, Jt808Message msg) {
        switch (msg.getMsgId()) {
            case MessageId.PLATFORM_GENERAL_RESPONSE -> {
                GeneralResponse r = msg.getBody();
                if (!r.isSuccess()) {
                    log.warn("{} 附件服务器拒绝 0x{}，结果 {}", tag, Integer.toHexString(r.getReplyMsgId()), r.getResult());
                    ctx.close();
                } else if (r.getReplyMsgId() == ActiveSafetyExtension.ALARM_ATTACHMENT_INFO) {
                    nextFile();
                } else if (r.getReplyMsgId() == ActiveSafetyExtension.FILE_INFO) {
                    sendWholeFile();
                }
            }
            case ActiveSafetyExtension.FILE_UPLOAD_RESULT -> onUploadResult(msg.getBody());
            default -> log.debug("{} 附件连接上收到 {}", tag, msg.getHeader());
        }
    }

    /**
     * 0x9212：完成就传下一个；要补传就只补列出来的那几段（这就是处理 0x9212 补传）
     */
    private void onUploadResult(UploadResult r) {
        if (r.result != UploadResult.RESEND) {
            nextFile();
            return;
        }
        if (++resendRounds > MAX_RESEND_ROUNDS) {
            log.warn("{} 文件 {} 补传 {} 次仍不完整，放弃", tag, r.name, MAX_RESEND_ROUNDS);
            channel.close();
            return;
        }
        LocalFile f = files.get(current);
        log.info("{} 附件服务器要求补传 {}：{}", tag, r.name, r.missing);
        for (Range range : r.missing) {
            sendRange(f, (int) range.offset, (int) range.length);
        }
        complete(f);
    }

    private void nextFile() {
        current++;
        resendRounds = 0;
        if (current >= files.size()) {
            stats.attachments.add(files.size());
            log.info("{} 报警 {}（{}）的 {} 个附件上传完成，用时 {} 毫秒", tag, command.alarmNo, alarm.typeName(), files.size(),
                    (System.nanoTime() - startNanos) / 1_000_000);
            channel.close();
            return;
        }
        LocalFile f = files.get(current);
        send(ActiveSafetyExtension.FILE_INFO, new FileInfo(f.name(), f.type(), f.data().length));
    }

    private void sendWholeFile() {
        LocalFile f = files.get(current);
        for (int off = 0; off < f.data().length; off += CHUNK_SIZE) {
            int len = Math.min(CHUNK_SIZE, f.data().length - off);
            if (dropOneChunk && off > 0) {
                // 模拟终端漏发了一帧（缓冲区满、写失败没有重试），附件服务器检查缺口后会要求补传
                dropOneChunk = false;
                continue;
            }
            sendRange(f, off, len);
        }
        complete(f);
    }

    private void sendRange(LocalFile f, int offset, int length) {
        int end = Math.min(f.data().length, offset + length);
        for (int off = offset; off < end; off += CHUNK_SIZE) {
            channel.write(new FileChunk(f.name(), off, Arrays.copyOfRange(f.data(), off, Math.min(end, off + CHUNK_SIZE))));
        }
        channel.flush();
    }

    private void complete(LocalFile f) {
        send(ActiveSafetyExtension.FILE_UPLOAD_COMPLETE, new FileInfo(f.name(), f.type(), f.data().length));
    }

    private void send(int msgId, Object body) {
        channel.writeAndFlush(new Jt808Message(Jt808Header.of(version, phone, msgId, serialNo++ & 0xFFFF), body));
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (timeout != null) {
            timeout.cancel(false);
        }
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.warn("{} 附件连接异常：{}", tag, cause.toString());
        ctx.close();
    }
}
