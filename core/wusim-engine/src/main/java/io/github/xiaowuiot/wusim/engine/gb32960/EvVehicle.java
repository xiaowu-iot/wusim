package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.GbFrameDecoder;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.jt808.Backoff;
import io.github.xiaowuiot.wusim.engine.motion.Polyline;
import io.github.xiaowuiot.wusim.engine.motion.VehicleMotion;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.MessageToByteEncoder;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.SplittableRandom;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 一台 GB/T 32960 新能源车的车载终端：按 VIN 登入 → 定时上报实时数据（整车、电机、位置、极值、报警、单体电压、温度）
 * → 心跳 → 停止时登出。断线后指数退避重连。
 * <p>
 * 和 808 终端一样，每台车一个虚拟线程，网络在共享的 EventLoop 上。车辆沿内置路线行驶，平台上看到的位置、车速、里程都是连续的。
 */
@Slf4j
public final class EvVehicle {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration LOGIN_TIMEOUT = Duration.ofSeconds(10);
    /** 隔多久把位置、里程、SOC 写进车辆状态存档 */
    private static final long STATE_SAVE_MILLIS = 10_000;

    private final int vehicleNo;
    private final String vin;
    private final String iccid;
    private final ServerAddress server;
    private final Duration interval;
    private final Duration heartbeat;
    private final Bootstrap bootstrap;
    private final SimulatorStats stats;
    private final VehicleStateStore states;
    private final VehicleMotion motion;
    private final BatteryModel battery;
    private final Backoff backoff = new Backoff(Duration.ofSeconds(1), Duration.ofSeconds(60));
    private final BlockingQueue<Object> inbox = new LinkedBlockingQueue<>(1024);
    private volatile boolean stopped;
    private volatile Thread thread;
    private volatile Channel channel;
    private int loginSerial;
    private long lastMotionAt;
    private long lastSavedAt;
    private boolean failureLogged;
    private final EngineListener listener;

    public EvVehicle(int vehicleNo, ServerAddress server, Duration interval, Duration heartbeat, Polyline route,
                     Bootstrap bootstrap, SimulatorStats stats, VehicleStateStore states) {
        this(vehicleNo, Gb32960Frames.vinOf(vehicleNo), server, interval, heartbeat, route, bootstrap, stats, states,
                EngineListener.NONE);
    }

    /**
     * 桌面版用：VIN 由界面指定，状态和收发报文报给 listener
     */
    public EvVehicle(int vehicleNo, String vin, ServerAddress server, Duration interval, Duration heartbeat, Polyline route,
                     Bootstrap bootstrap, SimulatorStats stats, VehicleStateStore states, EngineListener listener) {
        this.vehicleNo = vehicleNo;
        this.vin = vin;
        this.listener = listener == null ? EngineListener.NONE : listener;
        this.iccid = "8986" + String.format("%016d", vehicleNo);
        this.server = server;
        this.interval = interval;
        this.heartbeat = heartbeat;
        this.bootstrap = bootstrap;
        this.stats = stats;
        this.states = states;
        SplittableRandom random = new SplittableRandom(vin.hashCode());
        this.motion = new VehicleMotion(route, random);
        this.battery = new BatteryModel(random.split());
        // 上次运行停在哪、里程和电量多少，接着来
        states.get(vin).filter(motion::restore).ifPresent(s -> battery.restore(s.energy()));
    }

    public void start(Duration delay) {
        thread = Thread.ofVirtual().name("ev-" + vin).start(() -> run(delay));
    }

    public void stop() {
        stopped = true;
        Channel ch = channel;
        if (ch != null && ch.isActive()) {
            // 正常下线要登出，平台才知道这辆车是主动下线而不是掉线
            ch.writeAndFlush(Gb32960Frames.logout(vin, BeijingTime.now(), loginSerial)).addListener(f -> ch.close());
        }
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
    }

    public void join(Duration timeout) throws InterruptedException {
        Thread t = thread;
        if (t != null) {
            t.join(timeout);
        }
    }

    private void run(Duration delay) {
        lastMotionAt = System.currentTimeMillis();
        try {
            sleepDriving(delay);
            while (!stopped) {
                session();
                if (!stopped) {
                    sleepDriving(backoff.next());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("32960 车辆 {} 线程异常退出", vin, e);
        } finally {
            status(EngineListener.Status.STOPPED, null);
            saveState();
        }
    }

    private void status(EngineListener.Status s, String detail) {
        try {
            listener.status(vin, s, detail);
        } catch (RuntimeException ignored) {
            // 监听方出错不影响车辆
        }
    }

    private void session() throws InterruptedException {
        Channel ch;
        status(EngineListener.Status.CONNECTING, server.toString());
        try {
            ch = connect().get(CONNECT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            status(EngineListener.Status.OFFLINE, "连接平台 " + server + " 失败：" + (e instanceof ExecutionException ? e.getCause() : e).getMessage());
            if (!failureLogged) {
                failureLogged = true;
                log.warn("32960 车辆 {} 连接 {} 失败（{}），自动重试", vin, server,
                        (e instanceof ExecutionException ? e.getCause() : e).getMessage());
            }
            return;
        }
        failureLogged = false;
        channel = ch;
        inbox.clear();
        loginSerial = (loginSerial + 1) & 0xFFFF;
        status(EngineListener.Status.AUTHENTICATING, null);
        ch.writeAndFlush(Gb32960Frames.login(vin, BeijingTime.now(), loginSerial, iccid));
        stats.gbSent.increment();
        GbFrame reply = awaitLoginReply(ch);
        if (reply != null && reply.response != GbFrame.OK) {
            log.warn("32960 车辆 {} 登入被拒，应答标志 0x{}", vin, Integer.toHexString(reply.response));
            status(EngineListener.Status.OFFLINE, "登入被拒，应答标志 0x" + Integer.toHexString(reply.response));
            ch.close();
            return;
        }
        if (reply == null && !ch.isActive()) {
            status(EngineListener.Status.OFFLINE, "登入过程中连接断开");
            return;
        }
        backoff.reset();
        stats.gbOnline.incrementAndGet();
        log.info("32960 车辆 {} 登入{}（#{}，SOC {}%）", vin, reply == null ? "（平台没有应答，按成功处理）" : "成功", vehicleNo,
                Math.round(battery.soc()));
        status(EngineListener.Status.ONLINE, null);
        try {
            online(ch);
        } finally {
            if (!stopped) {
                status(EngineListener.Status.OFFLINE, "连接断开");
            }
            stats.gbOnline.decrementAndGet();
            channel = null;
            ch.close();
        }
    }

    private void online(Channel ch) throws InterruptedException {
        long nextReport = System.currentTimeMillis();
        long lastHeartbeat = nextReport;
        while (!stopped && ch.isActive()) {
            long now = System.currentTimeMillis();
            tickMotion(now);
            if (now >= nextReport) {
                double seconds = interval.toMillis() / 1000.0;
                ch.writeAndFlush(Gb32960Frames.realtime(vin, battery.next(motion.snapshot(), seconds, BeijingTime.now())));
                if (battery.charging()) {
                    // 充电桩上没充完不走
                    motion.holdParked(battery.secondsToFull());
                }
                stats.gbSent.increment();
                nextReport = now + interval.toMillis();
            }
            if (now - lastHeartbeat >= heartbeat.toMillis()) {
                // 心跳单独计时：平台靠它判断链路是否还通，和实时数据的间隔无关
                ch.writeAndFlush(Gb32960Frames.heartbeat(vin));
                stats.gbSent.increment();
                lastHeartbeat = now;
            }
            // 平台的应答不需要处理，取出来丢掉；关闭事件让循环马上结束
            Object e = inbox.poll(Math.clamp(Math.min(nextReport, lastHeartbeat + heartbeat.toMillis()) - now, 1, 1000), TimeUnit.MILLISECONDS);
            if (e == Closed.INSTANCE) {
                break;
            }
        }
        if (!stopped) {
            log.warn("32960 车辆 {} 连接断开，自动重连", vin);
        }
    }

    private GbFrame awaitLoginReply(Channel ch) throws InterruptedException {
        long until = System.currentTimeMillis() + LOGIN_TIMEOUT.toMillis();
        while (!stopped) {
            long left = until - System.currentTimeMillis();
            if (left <= 0) {
                return null;
            }
            Object e = inbox.poll(left, TimeUnit.MILLISECONDS);
            if (e == Closed.INSTANCE || !ch.isActive()) {
                return null;
            }
            if (e instanceof GbFrame f && f.command == Gb32960.LOGIN && !f.isRequest()) {
                return f;
            }
        }
        return null;
    }

    private void sleepDriving(Duration d) throws InterruptedException {
        long until = System.currentTimeMillis() + d.toMillis();
        long left;
        while (!stopped && (left = until - System.currentTimeMillis()) > 0) {
            Thread.sleep(Math.min(left, 1000));
            tickMotion(System.currentTimeMillis());
        }
    }

    private void tickMotion(long now) {
        double dt = (now - lastMotionAt) / 1000.0;
        if (dt > 0) {
            motion.advance(dt);
            lastMotionAt = now;
        }
        if (now - lastSavedAt >= STATE_SAVE_MILLIS) {
            saveState();
            lastSavedAt = now;
        }
    }

    private void saveState() {
        states.put(vin, motion.state().withEnergy(battery.soc()));
    }

    private CompletableFuture<Channel> connect() {
        CompletableFuture<Channel> f = new CompletableFuture<>();
        bootstrap.clone().handler(new ChannelInitializer<>() {
            @Override
            protected void initChannel(Channel c) {
                if (listener != EngineListener.NONE) {
                    c.pipeline().addLast(GbTap.NAME, new GbTap(vin, listener));
                }
                c.pipeline().addLast(new GbFrameDecoder()).addLast(ENCODER).addLast(new SimpleChannelInboundHandler<GbFrame>() {
                    @Override
                    protected void channelRead0(ChannelHandlerContext ctx, GbFrame msg) {
                        inbox.offer(msg);
                    }

                    @Override
                    public void channelInactive(ChannelHandlerContext ctx) {
                        inbox.offer(Closed.INSTANCE);
                    }

                    @Override
                    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                        ctx.close();
                    }
                });
            }
        }).connect(server.host(), server.port()).addListener((ChannelFuture cf) -> {
            if (cf.isSuccess()) {
                f.complete(cf.channel());
            } else {
                f.completeExceptionally(cf.cause());
            }
        });
        return f;
    }

    /** 当前位置、速度 */
    public io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot motionSnapshot() {
        return motion.snapshot();
    }

    /** 电池 SOC，% */
    public double soc() {
        return battery.soc();
    }

    public String vin() {
        return vin;
    }

    private enum Closed {
        INSTANCE
    }

    /**
     * 协议库只有解码器，编码器就一行：GbFrame 自己会写
     */
    private static final MessageToByteEncoder<GbFrame> ENCODER = new GbFrameEncoder();

    @ChannelHandler.Sharable
    static final class GbFrameEncoder extends MessageToByteEncoder<GbFrame> {
        @Override
        protected void encode(ChannelHandlerContext ctx, GbFrame msg, ByteBuf out) {
            msg.encode(out);
        }
    }
}
