package io.github.xiaowuiot.wusim.engine.media;

import io.github.xiaowuiot.protocol.jt1078.Jt1078Packet;
import io.github.xiaowuiot.protocol.jt1078.Jt1078PacketDecoder;
import io.github.xiaowuiot.protocol.jt1078.media.AudioCodec;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;

/**
 * 终端一侧的 1078 推流：连上平台在 0x9101 / 0x9201 里给的媒体服务器，按帧率画画面、编码、拆成 1078 包发出去。
 * <p>
 * 线程：网络收发在共享的 Netty EventLoop 上；画面渲染和 H.264 编码是 CPU 活，放在这路流自己的虚拟线程里，
 * 不占 IO 线程，几十路流同时推也不会拖慢其他车的心跳和位置。
 * <p>
 * 实时视频的时间是北京时间；录像回放从录像的开始时间往后走，支持暂停、倍速、拖动，走到结束时间自动停止。
 * 对讲时平台下发的声音延迟 0.6 秒回传（回声），用来验证双向都通。
 */
@Slf4j
public final class MediaPusher {

    private static final int WIDTH = 480;
    private static final int HEIGHT = 270;
    private static final int FPS = 10;
    private static final long FRAME_MILLIS = 1000 / FPS;
    /** 关键帧间隔：播放端最多等这么久就能出画面 */
    private static final long GOP_MILLIS = 4000;
    /** 一帧声音 40 毫秒：8000 Hz × 0.04 = 320 个采样 */
    private static final int AUDIO_SAMPLES = 320;
    private static final long AUDIO_MILLIS = 40;
    private static final long ECHO_DELAY_MILLIS = 600;

    /**
     * 一路流的参数
     *
     * @param sim           SIM 卡号（终端手机号）
     * @param tag           日志里标识这台车
     * @param plate         车牌，画在画面上
     * @param channel       逻辑通道号
     * @param host          媒体服务器地址
     * @param port          媒体服务器 TCP 端口
     * @param mode          推什么
     * @param playbackStart 回放的录像开始时间，实时流为 null
     * @param playbackEnd   回放的录像结束时间，null 表示不限
     */
    public record Spec(String sim, String tag, String plate, int channel, String host, int port, StreamMode mode,
                       LocalDateTime playbackStart, LocalDateTime playbackEnd) {

        public boolean playback() {
            return mode == StreamMode.PLAYBACK;
        }
    }

    private final Spec spec;
    private final DoubleSupplier speed;
    private final SimulatorStats stats;
    private final Consumer<MediaPusher> onStop;
    private final int simLength;
    private final AtomicBoolean stopped = new AtomicBoolean();
    /** 是否已计入"视频路数"：连接成功和停止可能在不同线程里交错，计数要成对 */
    private final AtomicBoolean counted = new AtomicBoolean();
    private final AtomicLong received = new AtomicLong();
    /** 对讲回声：[到期时间, G.711A 数据]，Netty 线程写，推流线程读 */
    private final ConcurrentLinkedDeque<Echo> echoes = new ConcurrentLinkedDeque<>();

    private volatile Channel channel;
    private volatile Thread worker;
    private volatile boolean paused;
    private volatile boolean videoOn;
    private volatile boolean audioOn;
    private volatile boolean forceKey;
    /** 回放时钟：录像里已经播了多少毫秒、倍速（负数是快退）、拖动目标 */
    private volatile double playbackSpeed = 1;
    private volatile LocalDateTime seekTo;

    private int seq;
    private long frames;
    private long bytes;

    private record Echo(long dueAt, byte[] alaw) {
    }

    public MediaPusher(Spec spec, DoubleSupplier speed, SimulatorStats stats, Consumer<MediaPusher> onStop) {
        this.spec = spec;
        this.speed = speed;
        this.stats = stats;
        this.onStop = onStop;
        this.videoOn = spec.mode().video();
        this.audioOn = spec.mode().audio();
        // 2016 版码流里 SIM 卡号 6 字节 BCD（12 位），更长的号码按 2019 版用 10 字节
        this.simLength = spec.sim().length() <= 12 ? 6 : 10;
    }

    /**
     * 连接媒体服务器，连上后在虚拟线程里开始推流。不阻塞调用方
     */
    public void start(Bootstrap shared) {
        Bootstrap b = shared.clone().option(ChannelOption.TCP_NODELAY, true)
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        if (spec.mode().downlinkAudio()) {
                            ch.pipeline().addLast(new Jt1078PacketDecoder(simLength));
                        }
                        ch.pipeline().addLast(new SimpleChannelInboundHandler<Object>() {
                            @Override
                            protected void channelRead0(ChannelHandlerContext ctx, Object msg) {
                                if (msg instanceof Jt1078Packet p) {
                                    onPlatformAudio(p);
                                }
                            }

                            @Override
                            public void channelInactive(ChannelHandlerContext ctx) {
                                stop();
                            }

                            @Override
                            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                log.debug("{} 通道 {} 推流连接异常：{}", spec.tag(), spec.channel(), cause.toString());
                                ctx.close();
                            }
                        });
                    }
                });
        b.connect(spec.host(), spec.port()).addListener((ChannelFuture f) -> {
            if (!f.isSuccess()) {
                log.warn("{} 通道 {} 连接媒体服务器 {}:{} 失败：{}", spec.tag(), spec.channel(), spec.host(), spec.port(),
                        f.cause().toString());
                stop();
                return;
            }
            channel = f.channel();
            if (stopped.get()) {
                channel.close();
                return;
            }
            counted.set(true);
            stats.streams.incrementAndGet();
            if (stopped.get() && counted.compareAndSet(true, false)) {
                // 计数前后恰好被停止：stop() 没看到计数，这里补减
                stats.streams.decrementAndGet();
                channel.close();
                return;
            }
            log.info("{} 通道 {}（{}）开始推{}到 {}:{}", spec.tag(), spec.channel(), CameraChannel.labelOf(spec.channel()),
                    spec.mode().label(), spec.host(), spec.port());
            worker = Thread.ofVirtual().name("media-" + spec.sim() + "-" + spec.channel()).start(this::pump);
        });
    }

    /**
     * 推流主循环：到点画一帧视频、发一帧声音，其余时间睡眠
     */
    private void pump() {
        FrameRenderer renderer = spec.mode().video() ? new FrameRenderer(WIDTH, HEIGHT, spec.channel(), spec.plate()) : null;
        H264Encoder encoder = spec.mode().video() ? new H264Encoder(WIDTH, HEIGHT) : null;
        long start = System.currentTimeMillis();
        long nextVideo = start;
        long nextAudio = start + AUDIO_MILLIS;
        long lastKey = 0;
        long audioSamples = 0;
        // 回放时钟：录像里的毫秒位置
        double playbackPos = 0;
        long lastTick = start;
        try {
            while (!stopped.get() && channel.isActive()) {
                long now = System.currentTimeMillis();
                if (spec.playback()) {
                    LocalDateTime target = seekTo;
                    if (target != null) {
                        seekTo = null;
                        playbackPos = Math.max(0, Duration.between(spec.playbackStart(), target).toMillis());
                    } else if (!paused) {
                        playbackPos = Math.max(0, playbackPos + (now - lastTick) * playbackSpeed);
                    }
                }
                lastTick = now;
                if (renderer != null && now >= nextVideo) {
                    nextVideo += FRAME_MILLIS;
                    if (!paused && videoOn) {
                        LocalDateTime t = spec.playback() ? spec.playbackStart().plusNanos((long) playbackPos * 1_000_000L).withNano(0)
                                : BeijingTime.now();
                        if (spec.playbackEnd() != null && spec.playback() && !t.isBefore(spec.playbackEnd())) {
                            log.info("{} 通道 {} 录像回放完毕", spec.tag(), spec.channel());
                            break;
                        }
                        if (!channel.isWritable()) {
                            // 网络跟不上：丢掉这一帧，下一帧强制关键帧，接收端才能从干净的画面接上
                            forceKey = true;
                        } else {
                            boolean key = frames == 0 || forceKey || now - lastKey >= GOP_MILLIS;
                            if (key) {
                                lastKey = now;
                                forceKey = false;
                            }
                            renderer.render(frames, t, speed.getAsDouble(), spec.playback() ? "回放" : null);
                            sendVideo(encoder.encode(renderer.y(), renderer.u(), renderer.v(), key), key, now, now - lastKey);
                            frames++;
                        }
                    }
                }
                if (spec.mode().audio() && now >= nextAudio) {
                    nextAudio += AUDIO_MILLIS;
                    if (!paused && audioOn && channel.isWritable()) {
                        sendAudio(audioFrame(audioSamples, now));
                        audioSamples += AUDIO_SAMPLES;
                    }
                }
                long wake = Math.min(renderer != null ? nextVideo : Long.MAX_VALUE, spec.mode().audio() ? nextAudio : Long.MAX_VALUE);
                long sleep = wake - System.currentTimeMillis();
                if (sleep > 0) {
                    Thread.sleep(sleep);
                } else if (sleep < -2000) {
                    // 机器太忙落后太多：不追帧，直接从现在开始
                    nextVideo = nextAudio = System.currentTimeMillis();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.warn("{} 通道 {} 推流出错：{}", spec.tag(), spec.channel(), e.toString());
        } finally {
            stop();
        }
    }

    private byte[] audioFrame(long samples, long now) {
        return switch (spec.mode()) {
            case TALK -> talkFrame(samples, now);
            // 广播只收不说：发静音，媒体服务器靠上行认出这条连接，才把声音发下来
            case BROADCAST -> AudioCodec.pcmToAlaw(new short[AUDIO_SAMPLES]);
            default -> engineFrame(samples);
        };
    }

    /**
     * 车内声音：发动机的低频嗡嗡声，音调随车速变化，音量很小
     */
    private byte[] engineFrame(long samples) {
        double hz = 60 + Math.min(120, speed.getAsDouble()) * 1.2;
        short[] pcm = new short[AUDIO_SAMPLES];
        for (int i = 0; i < pcm.length; i++) {
            double t = (samples + i) / (double) AudioCodec.SAMPLE_RATE;
            double v = 0.6 * Math.sin(2 * Math.PI * hz * t) + 0.3 * Math.sin(4 * Math.PI * hz * t);
            pcm[i] = (short) (v * 1500);
        }
        return AudioCodec.pcmToAlaw(pcm);
    }

    /**
     * 对讲：有到期的回声就发回声；没有时每 4 秒"嘀"一声，调度员能听出终端这边是通的
     */
    private byte[] talkFrame(long samples, long now) {
        Echo e = echoes.peekFirst();
        if (e != null && e.dueAt() <= now) {
            echoes.pollFirst();
            return e.alaw();
        }
        short[] pcm = new short[AUDIO_SAMPLES];
        if (echoes.isEmpty() && samples % (AudioCodec.SAMPLE_RATE * 4L) < AudioCodec.SAMPLE_RATE / 5) {
            for (int i = 0; i < pcm.length; i++) {
                pcm[i] = (short) (Math.sin(2 * Math.PI * 660 * (samples + i) / AudioCodec.SAMPLE_RATE) * 2500);
            }
        }
        return AudioCodec.pcmToAlaw(pcm);
    }

    /**
     * 平台下发的声音（在 Netty 线程里调用，只做解码和入队）。对讲时音量减半后延迟回传
     */
    private void onPlatformAudio(Jt1078Packet p) {
        if (p.dataType != Jt1078Packet.TYPE_AUDIO) {
            return;
        }
        long n = received.incrementAndGet();
        if (n == 1) {
            log.info("{} 通道 {} 收到平台下发的声音（{}）", spec.tag(), spec.channel(), spec.mode().label());
        }
        if (spec.mode() != StreamMode.TALK || echoes.size() >= 100) {
            return;
        }
        byte[] pcm = AudioCodec.toPcm(p.payloadType, p.body);
        if (pcm == null) {
            return;
        }
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            short s = (short) (((pcm[i] & 0xFF) | (pcm[i + 1] << 8)) / 2);
            pcm[i] = (byte) s;
            pcm[i + 1] = (byte) (s >> 8);
        }
        echoes.addLast(new Echo(System.currentTimeMillis() + ECHO_DELAY_MILLIS, AudioCodec.pcmToAlaw(pcm)));
    }

    private void sendVideo(byte[] data, boolean key, long ts, long sinceKey) {
        int n = (data.length + Jt1078Packet.MAX_BODY - 1) / Jt1078Packet.MAX_BODY;
        Channel ch = channel;
        for (int i = 0; i < n; i++) {
            int off = i * Jt1078Packet.MAX_BODY;
            byte[] body = Arrays.copyOfRange(data, off, Math.min(data.length, off + Jt1078Packet.MAX_BODY));
            int sub = n == 1 ? Jt1078Packet.ATOMIC : i == 0 ? Jt1078Packet.FIRST : i == n - 1 ? Jt1078Packet.LAST : Jt1078Packet.MIDDLE;
            Jt1078Packet p = new Jt1078Packet(Jt1078Packet.PT_H264, i == n - 1, nextSeq(), spec.sim(), spec.channel(),
                    key ? Jt1078Packet.TYPE_I : Jt1078Packet.TYPE_P, sub, ts, (int) Math.min(0xFFFF, sinceKey),
                    (int) FRAME_MILLIS, body);
            write(ch, p, i == n - 1);
        }
    }

    private void sendAudio(byte[] alaw) {
        // 海思头：00 01 (长度/2) 00，多数终端的 G.711 都带这个头
        byte[] body = new byte[4 + alaw.length];
        body[1] = 1;
        body[2] = (byte) (alaw.length / 2);
        System.arraycopy(alaw, 0, body, 4, alaw.length);
        write(channel, new Jt1078Packet(Jt1078Packet.PT_G711A, true, nextSeq(), spec.sim(), spec.channel(),
                Jt1078Packet.TYPE_AUDIO, Jt1078Packet.ATOMIC, System.currentTimeMillis(), 0, 0, body), true);
    }

    private void write(Channel ch, Jt1078Packet p, boolean flush) {
        ByteBuf buf = ch.alloc().buffer(Jt1078Packet.headerLength(simLength, p.dataType) + p.body.length);
        p.encode(buf, simLength);
        int size = buf.readableBytes();
        bytes += size;
        stats.mediaBytes.add(size);
        if (flush) {
            ch.writeAndFlush(buf, ch.voidPromise());
        } else {
            ch.write(buf, ch.voidPromise());
        }
    }

    private int nextSeq() {
        int s = seq;
        seq = (seq + 1) & 0xFFFF;
        return s;
    }

    // ==================== 控制（0x9102 / 0x9202，在终端线程里调用） ====================

    public void pause() {
        paused = true;
        log.info("{} 通道 {} 暂停推流", spec.tag(), spec.channel());
    }

    public void resume() {
        paused = false;
        forceKey = true;
        log.info("{} 通道 {} 恢复推流", spec.tag(), spec.channel());
    }

    /**
     * 只关音频或只关视频；两样都关了就停止推流
     */
    public void close(boolean audio, boolean video) {
        if (audio) {
            audioOn = false;
        }
        if (video) {
            videoOn = false;
        }
        if ((!audioOn || !spec.mode().audio()) && (!videoOn || !spec.mode().video())) {
            stop();
        } else {
            log.info("{} 通道 {} 关闭{}", spec.tag(), spec.channel(), audio ? "音频" : "视频");
        }
    }

    /**
     * 切换主子码流：模拟器只有一种码流，下一帧发关键帧，播放端马上能接上
     */
    public void switchStream(int streamType) {
        forceKey = true;
        log.info("{} 通道 {} 切换到{}", spec.tag(), spec.channel(), streamType == 0 ? "主码流" : "子码流");
    }

    /**
     * 回放倍速，负数表示快退
     */
    public void playbackSpeed(double times) {
        playbackSpeed = times == 0 ? 1 : times;
        paused = false;
        forceKey = true;
        log.info("{} 通道 {} 回放速度 {} 倍", spec.tag(), spec.channel(), playbackSpeed);
    }

    /**
     * 回放拖动到录像里的某个时刻
     */
    public void seek(LocalDateTime position) {
        if (!spec.playback() || position == null) {
            return;
        }
        LocalDateTime p = position.isBefore(spec.playbackStart()) ? spec.playbackStart() : position;
        if (spec.playbackEnd() != null && p.isAfter(spec.playbackEnd())) {
            p = spec.playbackEnd();
        }
        seekTo = p;
        paused = false;
        forceKey = true;
        log.info("{} 通道 {} 回放拖动到 {}", spec.tag(), spec.channel(), p);
    }

    public void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        if (counted.compareAndSet(true, false)) {
            stats.streams.decrementAndGet();
        }
        Channel ch = channel;
        if (ch != null) {
            ch.close();
        }
        Thread w = worker;
        if (w != null && w != Thread.currentThread()) {
            w.interrupt();
        }
        if (spec.mode().downlinkAudio()) {
            log.info("{} 通道 {} 结束{}，共收到平台声音 {} 包", spec.tag(), spec.channel(), spec.mode().label(), received.get());
        } else if (ch != null) {
            log.info("{} 通道 {} 停止推{}，共 {} 帧，{} KB", spec.tag(), spec.channel(), spec.mode().label(), frames, bytes / 1024);
        }
        if (onStop != null) {
            onStop.accept(this);
        }
    }

    public boolean isStopped() {
        return stopped.get();
    }

    public StreamMode mode() {
        return spec.mode();
    }

    public Spec spec() {
        return spec;
    }

    /**
     * 已推的视频帧数
     */
    public long frames() {
        return frames;
    }

    /**
     * 收到平台下发的声音包数
     */
    public long received() {
        return received.get();
    }
}
