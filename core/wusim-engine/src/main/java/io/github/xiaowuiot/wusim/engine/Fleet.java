package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.config.VersionMode;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.fault.FaultTiming;
import io.github.xiaowuiot.wusim.engine.gb32960.EvVehicle;
import io.github.xiaowuiot.wusim.engine.gb28181.GbConfig;
import io.github.xiaowuiot.wusim.engine.gb28181.GbDevice;
import io.github.xiaowuiot.wusim.engine.jt808.ReplyPolicy;
import io.github.xiaowuiot.wusim.engine.jt808.AuthCodeStore;
import io.github.xiaowuiot.wusim.engine.jt808.Terminal;
import io.github.xiaowuiot.wusim.engine.jt808.TerminalProfile;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.WriteBufferWaterMark;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.concurrent.DefaultThreadFactory;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 桌面版用的一组终端：共享一个 EventLoopGroup、鉴权码存档和车辆状态存档，运行时可以一台一台地上线、下线。
 * <p>
 * 和 {@link Simulator} 的区别：Simulator 按命令行参数一次造好 N 台车一直跑到退出；Fleet 由界面驱动，每台终端的参数
 * （平台地址、协议版本、上报间隔……）可以各不相同。{@link Terminal} 停了就不能再启动，所以「上线」总是新建一个 Terminal，
 * 「下线」是停掉它（位置、里程照样存档，下次上线接着开）。
 * <p>
 * 同一台终端的上线、下线按调用顺序串行执行（前一个停干净了才起下一个），都不阻塞调用方。
 */
@Slf4j
public final class Fleet implements AutoCloseable {

    /**
     * 一台终端上线要用的参数
     *
     * @param vehicleNo         车号（从 1 开始），决定分到哪条路线、随机数种子；同一台设备每次要一样
     * @param phone             终端号
     * @param plate             车牌
     * @param version           协议版本
     * @param server            平台地址
     * @param reportInterval    行驶时位置上报间隔
     * @param heartbeatInterval 心跳间隔
     * @param activeSafety      是否产生主动安全报警
     * @param video             是否响应 1078 音视频指令
     * @param faults            故障场景，一般为空
     * @param faultScale        故障场景的节奏：1 是默认节奏（几分钟出一次），0.1 表示压缩到十分之一（演示用）
     * @param protocol          jt808 或 gb32960（新能源车，phone 是 VIN，版本、主动安全、音视频、故障场景不适用）
     */
    public record Device(int vehicleNo, String phone, String plate, Jt808Version version, ServerAddress server,
                         Duration reportInterval, Duration heartbeatInterval, boolean activeSafety, boolean video,
                         Set<Fault> faults, double faultScale, String protocol) {

        public static final String JT808 = "jt808";
        public static final String GB32960 = "gb32960";
        public static final String GB28181 = "gb28181";

        public Device {
            faults = faults == null ? Set.of() : Set.copyOf(faults);
            faultScale = faultScale <= 0 ? 1 : faultScale;
            protocol = protocol == null || protocol.isBlank() ? JT808 : protocol;
        }

        public Device(int vehicleNo, String phone, String plate, Jt808Version version, ServerAddress server,
                      Duration reportInterval, Duration heartbeatInterval, boolean activeSafety, boolean video,
                      Set<Fault> faults) {
            this(vehicleNo, phone, plate, version, server, reportInterval, heartbeatInterval, activeSafety, video, faults, 1, JT808);
        }

        public boolean gb() {
            return GB32960.equals(protocol);
        }
    }

    private static final Duration STOP_WAIT = Duration.ofSeconds(3);

    private final SimulatorStats stats = new SimulatorStats();
    private final EventLoopGroup group;
    private final Bootstrap bootstrap;
    private final ExecutorService offload = Executors.newVirtualThreadPerTaskExecutor();
    private final AuthCodeStore authCodes;
    private final VehicleStateStore vehicleStates;
    private final RouteBook routes;
    private final EngineListener listener;
    private final Map<String, Slot> slots = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private volatile ReplyPolicy replies = ReplyPolicy.DEFAULT;
    /** 给每个终端的上下文用：委托给当前的 replies，改了规则不用重启终端 */
    private final ReplyPolicy livePolicy = new ReplyPolicy() {
        @Override
        public Reply decide(String phone, int msgId) {
            return replies.decide(phone, msgId);
        }

        @Override
        public int upgradeResult() {
            return replies.upgradeResult();
        }
    };

    /** 一台终端的位置：当前在跑的 Terminal 或 32960 车辆（没有就是 null），以及排队中的启停动作 */
    private static final class Slot {
        volatile Terminal terminal;
        volatile EvVehicle ev;
        volatile GbDevice gb;
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
    }

    /**
     * @param dataDir  鉴权码、车辆状态存在这里
     * @param listener 状态和收发报文报给谁
     */
    public Fleet(Path dataDir, EngineListener listener) {
        this.listener = listener == null ? EngineListener.NONE : listener;
        this.routes = RouteBook.load();
        this.group = new MultiThreadIoEventLoopGroup(0, new DefaultThreadFactory("fleet-io", true), NioIoHandler.newFactory());
        this.bootstrap = new Bootstrap().group(group).channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.SO_KEEPALIVE, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
                .option(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(512 * 1024, 1024 * 1024));
        this.authCodes = new AuthCodeStore(dataDir);
        this.vehicleStates = new VehicleStateStore(dataDir);
    }

    /**
     * 上线：已经在跑的先停掉，再按新参数起一个，delay 后第一次连接（批量上线时错开）
     */
    public CompletableFuture<Void> online(Device d, Duration delay) {
        if (closed) {
            throw new IllegalStateException("已关闭");
        }
        Duration wait = delay == null ? Duration.ZERO : delay;
        if (d.gb()) {
            if (d.phone() == null || !d.phone().matches("[0-9A-Z]{17}")) {
                throw new IllegalArgumentException("VIN 要 17 位大写字母或数字：" + d.phone());
            }
            return enqueue(d.phone(), slot -> {
                stopSlot(slot);
                EvVehicle ev = new EvVehicle(d.vehicleNo(), d.phone(), d.server(), d.reportInterval(), d.heartbeatInterval(),
                        routes.routeFor(d.vehicleNo() + routes.routes().size() / 2), bootstrap, stats, vehicleStates, listener);
                slot.ev = ev;
                ev.start(wait);
            });
        }
        // 参数不合法（比如 2013 版用了 13 位终端号）在这里就抛出去，不放进队列
        TerminalProfile profile = new TerminalProfile(d.vehicleNo(), d.phone(), d.plate(), d.version(), d.faults());
        SimulatorContext context = contextFor(d);
        return enqueue(d.phone(), slot -> {
            stopSlot(slot);
            Terminal t = new Terminal(profile, context);
            slot.terminal = t;
            t.start(wait);
        });
    }

    /**
     * GB/T 28181 设备上线：已经在跑的先停掉（会注销），再按新参数起一个
     *
     * @param ffmpeg 推本地视频文件用的 ffmpeg，null 用 PATH 里的
     */
    public CompletableFuture<Void> onlineGb(GbConfig cfg, Duration delay, String ffmpeg) {
        if (closed) {
            throw new IllegalStateException("已关闭");
        }
        Duration wait = delay == null ? Duration.ZERO : delay;
        return enqueue(cfg.deviceId(), slot -> {
            stopSlot(slot);
            GbDevice d = new GbDevice(cfg, routes.routeFor(cfg.vehicleNo()), bootstrap, vehicleStates, listener, ffmpeg);
            slot.gb = d;
            d.start(wait);
        });
    }

    /** 正在跑的国标设备 */
    public Optional<GbDevice> gb(String id) {
        Slot s = slots.get(id);
        return Optional.ofNullable(s == null ? null : s.gb);
    }

    /**
     * 下线：停掉这台终端（会断开连接，不再重连）
     */
    public CompletableFuture<Void> offline(String phone) {
        return enqueue(phone, slot -> stopSlot(slot));
    }

    /**
     * 下线并忘掉这台终端，鉴权码一起删（删除设备时用）
     */
    public CompletableFuture<Void> remove(String phone) {
        return offline(phone).thenRun(() -> {
            slots.remove(phone);
            authCodes.remove(phone);
        });
    }

    /**
     * 正在跑的终端（连接中、在线、等重连都算）
     */
    /** 正在跑的 32960 车辆 */
    public Optional<EvVehicle> ev(String phone) {
        Slot s = slots.get(phone);
        return Optional.ofNullable(s == null ? null : s.ev);
    }

    /** 这台设备在跑（808 终端或 32960 车辆） */
    public boolean running(String phone) {
        Slot s = slots.get(phone);
        return s != null && (s.terminal != null || s.ev != null || s.gb != null);
    }

    /** 换应答规则，在跑的终端马上生效 */
    public void replies(ReplyPolicy p) {
        this.replies = p == null ? ReplyPolicy.DEFAULT : p;
    }

    public Optional<Terminal> terminal(String phone) {
        Slot s = slots.get(phone);
        return Optional.ofNullable(s == null ? null : s.terminal);
    }

    /**
     * 从这台终端的连接原样发一帧
     *
     * @return 不在线时 false
     */
    public boolean sendWire(String phone, byte[] frame) {
        Optional<GbDevice> gb = gb(phone);
        if (gb.isPresent()) {
            return gb.get().sendRaw(frame);
        }
        return terminal(phone).map(t -> t.sendWire(frame)).orElse(false);
    }

    /** 本地保存的鉴权码 */
    public String authCode(String phone) {
        return authCodes.get(phone);
    }

    public SimulatorStats stats() {
        return stats;
    }

    public RouteBook routes() {
        return routes;
    }

    private SimulatorContext contextFor(Device d) {
        SimulatorOptions o = SimulatorOptions.builder()
                .server(d.server()).count(1).startPhone(1)
                .versionMode(VersionMode.V2019)
                .reportInterval(d.reportInterval()).heartbeatInterval(d.heartbeatInterval())
                .noFaults(true).activeSafety(d.activeSafety()).video(d.video())
                .faultTiming(FaultTiming.defaults().scaled(d.faultScale()))
                .build();
        return new SimulatorContext(o, stats, authCodes, vehicleStates, bootstrap, routes, offload, listener, livePolicy);
    }

    private synchronized CompletableFuture<Void> enqueue(String phone, java.util.function.Consumer<Slot> action) {
        Slot slot = slots.computeIfAbsent(phone, k -> new Slot());
        CompletableFuture<Void> next = slot.chain.handle((v, e) -> null).thenRunAsync(() -> action.accept(slot), offload);
        slot.chain = next;
        return next;
    }

    private static void stopSlot(Slot slot) {
        stopAndWait(slot.terminal);
        slot.terminal = null;
        GbDevice gb = slot.gb;
        if (gb != null) {
            gb.stop();
            try {
                gb.join(STOP_WAIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            slot.gb = null;
        }
        EvVehicle ev = slot.ev;
        if (ev != null) {
            ev.stop();
            try {
                ev.join(STOP_WAIT);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            slot.ev = null;
        }
    }

    private static void stopAndWait(Terminal t) {
        if (t == null) {
            return;
        }
        t.stop();
        try {
            t.join(STOP_WAIT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        closed = true;
        slots.values().forEach(s -> {
            Terminal t = s.terminal;
            if (t != null) {
                t.stop();
            }
            EvVehicle ev = s.ev;
            if (ev != null) {
                ev.stop();
            }
            GbDevice gb = s.gb;
            if (gb != null) {
                gb.stop();
            }
        });
        for (Slot s : slots.values()) {
            stopSlot(s);
        }
        offload.shutdownNow();
        authCodes.close();
        vehicleStates.close();
        group.shutdownGracefully(100, 2000, TimeUnit.MILLISECONDS).syncUninterruptibly();
        log.info("终端组已停止");
    }
}
