package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.protocol.adas.ActiveSafetyExtension;
import io.github.xiaowuiot.protocol.adas.SafetyAlarm;
import io.github.xiaowuiot.protocol.jt1078.Jt1078Extension;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.AlarmExtras;
import io.github.xiaowuiot.protocol.jt808.body.AreaAlarmInfo;
import io.github.xiaowuiot.protocol.jt808.body.Auth;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationBatch;
import io.github.xiaowuiot.protocol.jt808.body.Register;
import io.github.xiaowuiot.protocol.jt808.body.RegisterResponse;
import io.github.xiaowuiot.wusim.engine.SimulatorContext;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import io.github.xiaowuiot.wusim.engine.fault.FaultTiming;
import io.github.xiaowuiot.wusim.engine.media.MediaSessions;
import io.github.xiaowuiot.wusim.engine.motion.GeoMath;
import io.github.xiaowuiot.wusim.engine.motion.LatLng;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;
import io.github.xiaowuiot.wusim.engine.motion.VehicleMotion;
import io.github.xiaowuiot.wusim.engine.safety.SafetyAlarmGenerator;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 一台模拟终端。状态机：连接 → 注册（没有鉴权码时）→ 鉴权 → 在线（定时位置 + 心跳，应答平台指令）→ 断线重连。
 * <p>
 * 线程模型：每台车一个<b>虚拟线程</b>跑这个状态机，网络收发在所有车共享的 Netty EventLoop 上。
 * Netty 线程只把收到的消息放进收件箱，车的所有状态只在自己的虚拟线程里读写，不需要锁；
 * 几千台车就是几千个虚拟线程，占的只是几 KB 的栈，平台线程数只有 Netty 的 IO 线程那几个。
 * <p>
 * 车辆的运动一直在推进（断网时也是），断网期间的位置在补传场景里缓存起来，上线后用 0x0704 补传。
 */
@Slf4j
public final class Terminal {

    static {
        // 1078、主动安全的下行消息（0x9101、0x9208 等）要先登记解码器，否则收到的是原始字节
        Jt1078Extension.register();
        ActiveSafetyExtension.register();
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(10);
    private static final int INBOX_CAPACITY = 4096;
    /** 隔多久把位置、里程写进车辆状态存档（内存里，落盘由存档批量做） */
    private static final long STATE_SAVE_MILLIS = 10_000;

    private final TerminalProfile profile;
    private final SimulatorContext context;
    private final SimulatorOptions options;
    private final FaultTiming timing;
    private final SimulatorStats stats;
    private final AuthCodeStore authCodes;
    private final EngineListener listener;
    /** 这次没连上或掉线的原因，报 OFFLINE 时带出去 */
    private String problem;
    private final SplittableRandom random;
    private final BlockingQueue<TerminalEvent> inbox = new LinkedBlockingQueue<>(INBOX_CAPACITY);
    private final PriorityQueue<Timer> timers = new PriorityQueue<>();
    private final Backoff backoff = new Backoff(Duration.ofSeconds(1), Duration.ofSeconds(60));

    private final VehicleMotion motion;
    private final TerminalSettings settings;
    private final AlarmState alarms = new AlarmState();
    private final AreaBook areas = new AreaBook();
    private final BlindAreaBuffer blind = new BlindAreaBuffer();
    private final SafetyAlarmGenerator safety;
    private final MediaSessions media;
    private final CommandHandler commands;
    private final int altitude;
    /** 记录仪速度来自车速传感器，和 GPS 速度差一点：每台车的标定误差 -2% ~ +3% */
    private final double recorderFactor;
    /** 卫星数、信号强度的基准值，各车不同，随时间慢慢起伏 */
    private final int satelliteBase;
    private final int signalBase;

    private volatile MotionSnapshot snapshot;
    private volatile boolean stopped;
    private volatile Thread thread;
    private volatile Jt808Link link;
    private volatile boolean online;

    private long timerSeq;
    private long lastMotionAt;
    private long nextReportAt;
    private long onlineSince;
    private boolean everOnline;
    private boolean connectFailureLogged;
    private String disconnectReason;
    /** 临时位置跟踪（0x8202）：间隔和截止时间 */
    private Duration trackingInterval;
    private long trackingUntil;
    private boolean doorLocked;
    private String firmware = TerminalProfile.FIRMWARE_VERSION;

    // 故障场景的状态
    private long blindUntil;
    private boolean offlineForever;
    private long nextOverspeedAt;
    private long nextEmergencyAt;
    private long nextBadFrameAt;
    private long nextDriftAt;
    private long emergencyPressedAt;
    private long fatiguedSince = -1;
    private LatLng lastValid;
    private boolean zeroNext;
    private long lastSavedAt;

    private final AtomicLong locationsSent = new AtomicLong();
    private final AtomicLong backfilled = new AtomicLong();

    public Terminal(TerminalProfile profile, SimulatorContext context) {
        this.profile = profile;
        this.context = context;
        this.options = context.options();
        this.timing = options.faultTiming();
        this.stats = context.stats();
        this.authCodes = context.authCodes();
        this.listener = context.listener() == null ? EngineListener.NONE : context.listener();
        this.random = new SplittableRandom(profile.phone().hashCode() * 31L + profile.vehicleNo());
        // 疲劳驾驶场景：一直不停车，阈值和最小休息时间都压缩成几分钟；其他车按国标默认值
        boolean fatigue = profile.has(Fault.FATIGUE);
        Duration minRest = fatigue ? timing.fatigueRest() : VehicleMotion.DEFAULT_MIN_REST;
        this.settings = new TerminalSettings(profile, options.server(), options.heartbeatInterval(), options.reportInterval(),
                fatigue ? timing.fatigueLimit() : Duration.ofHours(4), fatigue ? timing.fatigueWarning() : Duration.ofMinutes(30),
                minRest);
        this.motion = new VehicleMotion(context.routes().routeFor(profile.vehicleNo()), random, fatigue, minRest);
        // 上次运行停在哪、里程多少，接着来
        context.vehicleStates().get(profile.phone()).ifPresent(motion::restore);
        this.snapshot = motion.snapshot();
        this.lastValid = snapshot.position();
        this.recorderFactor = 0.98 + random.nextDouble() * 0.05;
        this.satelliteBase = 10 + random.nextInt(5);
        this.signalBase = 18 + random.nextInt(10);
        this.safety = options.activeSafety()
                ? new SafetyAlarmGenerator(profile.terminalId(), options.safetyInterval(), random.split()) : null;
        this.media = new MediaSessions(context.bootstrap(), stats, profile.phone(), profile.tag(), profile.plate(),
                () -> snapshot.speedKmh());
        this.commands = new CommandHandler(this);
        this.altitude = 15 + profile.vehicleNo() % 40;
    }

    // ==================== 启停 ====================

    /**
     * 在自己的虚拟线程里开始运行，delay 后才第一次连接（几千台车错开连接）
     */
    public void start(Duration delay) {
        thread = Thread.ofVirtual().name("terminal-" + profile.phone()).start(() -> run(delay));
    }

    public void stop() {
        stopped = true;
        Thread t = thread;
        if (t != null) {
            t.interrupt();
        }
        Jt808Link l = link;
        if (l != null) {
            l.close();
        }
        media.stopAll();
    }

    /**
     * 等虚拟线程退出
     */
    public void join(Duration timeout) throws InterruptedException {
        Thread t = thread;
        if (t != null) {
            t.join(timeout);
        }
    }

    private void run(Duration delay) {
        lastMotionAt = now();
        try {
            waitOffline(delay);
            while (!stopped) {
                if (offlineForever) {
                    // 离线不连场景：车还在跑，只是再也不连平台
                    waitOffline(Duration.ofMinutes(1));
                    continue;
                }
                session();
                if (stopped) {
                    break;
                }
                long now = now();
                Duration wait = blindUntil > now ? Duration.ofMillis(blindUntil - now)
                        : profile.has(Fault.AUTH_FAIL) && !everOnline ? timing.authRetry() : backoff.next();
                waitOffline(wait);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("{} 终端线程异常退出", profile.tag(), e);
        } finally {
            status(EngineListener.Status.STOPPED, null);
            saveState();
            Jt808Link l = link;
            if (l != null) {
                l.close();
            }
            media.stopAll();
        }
    }

    /**
     * 一次连接的完整过程：连接、握手、在线，直到断开
     */
    private void session() throws InterruptedException {
        Jt808Link l;
        problem = null;
        status(EngineListener.Status.CONNECTING, options.server().toString());
        try {
            l = Jt808Link.connect(context.bootstrap(), options.server(), profile, inbox, stats, listener)
                    .get(CONNECT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            Throwable cause = e instanceof ExecutionException ? e.getCause() : e;
            status(EngineListener.Status.OFFLINE, "连接平台 " + options.server() + " 失败：" + cause.getMessage());
            if (!connectFailureLogged) {
                connectFailureLogged = true;
                log.warn("{} 连接平台 {} 失败（{}），自动重试", profile.tag(), options.server(), cause.getMessage());
            }
            return;
        }
        connectFailureLogged = false;
        link = l;
        if (everOnline) {
            stats.reconnects.increment();
        }
        try {
            if (handshake(l)) {
                backoff.reset();
                online(l);
            }
        } catch (LinkClosedException e) {
            log.debug("{} 握手过程中连接断开", profile.tag());
            problem = "握手过程中连接断开";
        } finally {
            l.close();
            link = null;
            media.stopAll();
            if (!stopped) {
                status(EngineListener.Status.OFFLINE, problem != null ? problem : "连接断开");
            }
        }
    }

    // ==================== 注册、鉴权 ====================

    private boolean handshake(Jt808Link l) throws InterruptedException {
        if (profile.has(Fault.AUTH_FAIL)) {
            return authWithWrongCode(l);
        }
        String code = authCodes.get(profile.phone());
        if (code == null) {
            code = register(l);
            if (code == null) {
                return false;
            }
        }
        if (authenticate(l, code)) {
            return true;
        }
        // 鉴权码失效（平台清了档案、换了平台）：在同一条连接上重新注册一次
        stats.authFailures.increment();
        log.warn("{} 鉴权失败，本地鉴权码可能已失效，重新注册", profile.tag());
        authCodes.remove(profile.phone());
        code = register(l);
        if (code != null && authenticate(l, code)) {
            return true;
        }
        if (code != null) {
            stats.authFailures.increment();
            log.warn("{} 重新注册后鉴权仍然失败", profile.tag());
        }
        return false;
    }

    /**
     * 鉴权失败场景：用平台不可能发出的鉴权码，被拒后隔一段时间在同一条连接上再试，直到平台断开连接
     */
    private boolean authWithWrongCode(Jt808Link l) throws InterruptedException {
        String wrong = "WRONG-" + profile.phone().substring(Math.max(0, profile.phone().length() - 4));
        while (!stopped) {
            Optional<GeneralResponse> r = sendAuth(l, wrong);
            if (r.isEmpty()) {
                return false;
            }
            if (r.get().isSuccess()) {
                return true;
            }
            stats.authFailures.increment();
            status(EngineListener.Status.OFFLINE, "鉴权被拒（故障场景：故意用错误的鉴权码），" + timing.authRetry().toSeconds() + " 秒后重试");
            log.info("{} 鉴权被拒（故障场景：故意用错误的鉴权码），{} 秒后重试", profile.tag(), timing.authRetry().toSeconds());
            pauseOnLink(l, timing.authRetry());
        }
        return false;
    }

    /**
     * @return 鉴权码，失败返回 null
     */
    private String register(Jt808Link l) throws InterruptedException {
        status(EngineListener.Status.REGISTERING, null);
        l.send(MessageId.REGISTER, new Register().setProvince((int) TerminalSettings.PROVINCE_ID)
                .setCity((int) TerminalSettings.CITY_ID).setMakerId(TerminalProfile.MAKER_ID).setModel(TerminalProfile.MODEL)
                .setTerminalId(profile.terminalId()).setPlateColor(TerminalProfile.PLATE_COLOR_BLUE).setPlate(profile.plate()));
        Optional<Jt808Message> m = await(l, msg -> msg.getMsgId() == MessageId.REGISTER_RESPONSE, RESPONSE_TIMEOUT);
        if (m.isEmpty()) {
            log.warn("{} 等注册应答超时", profile.tag());
            problem = "等注册应答超时";
            return null;
        }
        RegisterResponse r = m.get().getBody();
        if (r.getResult() != RegisterResponse.SUCCESS || r.getAuthCode() == null || r.getAuthCode().isEmpty()) {
            log.warn("{} 注册失败：{}。平台上要先建好这台终端的档案（终端号 {}），或者打开自动注册", profile.tag(),
                    registerResult(r.getResult()), profile.phone());
            problem = "注册失败：" + registerResult(r.getResult());
            return null;
        }
        authCodes.put(profile.phone(), r.getAuthCode());
        stats.registered.increment();
        log.info("{} 注册成功，鉴权码已保存", profile.tag());
        return r.getAuthCode();
    }

    private boolean authenticate(Jt808Link l, String code) throws InterruptedException {
        Optional<GeneralResponse> r = sendAuth(l, code);
        return r.isPresent() && r.get().isSuccess();
    }

    private Optional<GeneralResponse> sendAuth(Jt808Link l, String code) throws InterruptedException {
        status(EngineListener.Status.AUTHENTICATING, null);
        // 2019 版鉴权要带 IMEI 和软件版本号
        l.send(MessageId.AUTH, l.version() == Jt808Version.V2019 ? new Auth(code, profile.imei(), firmware) : new Auth(code));
        Optional<Jt808Message> m = await(l, msg -> msg.getMsgId() == MessageId.PLATFORM_GENERAL_RESPONSE
                && msg.<GeneralResponse>getBody().getReplyMsgId() == MessageId.AUTH, RESPONSE_TIMEOUT);
        if (m.isEmpty()) {
            log.warn("{} 等鉴权应答超时", profile.tag());
            problem = "等鉴权应答超时";
        } else if (!m.get().<GeneralResponse>getBody().isSuccess()) {
            problem = "鉴权失败，平台回 " + m.get().<GeneralResponse>getBody().getResult();
        }
        return m.map(Jt808Message::getBody);
    }

    // ==================== 在线 ====================

    private void online(Jt808Link l) throws InterruptedException {
        long now = now();
        online = true;
        onlineSince = now;
        problem = null;
        status(EngineListener.Status.ONLINE, null);
        stats.online.incrementAndGet();
        log.info("{} {}（终端号 {}，{}，{}）", profile.tag(), everOnline ? "重新上线" : "上线", profile.phone(),
                profile.describe(), snapshot.routeName());
        everOnline = true;
        initFaultTimers(now);
        try {
            if (!blind.isEmpty()) {
                flushBlindArea(l);
            }
            if (l.version() == Jt808Version.V2019) {
                // 2019 版终端上线后先校一下时钟
                l.send(MessageId.QUERY_SERVER_TIME, null);
            }
            // 上线立即报一次位置，平台马上能看到车在哪
            reportNow();
            while (!stopped) {
                now = now();
                tickMotion(now);
                runTimers(now);
                if (disconnectReason != null) {
                    log.info("{} {}", profile.tag(), disconnectReason);
                    problem = disconnectReason;
                    disconnectReason = null;
                    return;
                }
                faultTick(now);
                if (now >= nextReportAt) {
                    report(l, now);
                    nextReportAt = now + reportInterval(now).toMillis();
                }
                if (now - l.lastSentAt() >= settings.heartbeat().toMillis()) {
                    l.send(MessageId.HEARTBEAT, null);
                }
                long wake = Math.min(nextReportAt, Math.min(nextTimerAt(), now + 1000));
                TerminalEvent e = inbox.poll(Math.max(1, wake - now), TimeUnit.MILLISECONDS);
                while (e != null) {
                    if (!dispatch(l, e)) {
                        return;
                    }
                    e = inbox.poll();
                }
            }
        } finally {
            online = false;
            stats.online.decrementAndGet();
            if (!stopped && blindUntil <= now() && !offlineForever) {
                log.warn("{} 与平台的连接断开，自动重连", profile.tag());
            }
        }
    }

    /**
     * @return false 表示当前连接已经断开
     */
    private boolean dispatch(Jt808Link l, TerminalEvent e) {
        return switch (e) {
            case TerminalEvent.Inbound in when in.channel() == l.channel() -> {
                handleInbound(l, in.message());
                yield true;
            }
            case TerminalEvent.Closed c when c.channel() == l.channel() -> false;
            // 之前连接的残留事件
            case TerminalEvent.Inbound in -> true;
            case TerminalEvent.Closed c -> true;
        };
    }

    /**
     * 处理平台发来的一条消息（包级可见，测试直接调用）
     */
    void handleInbound(Jt808Link l, Jt808Message msg) {
        int id = msg.getMsgId();
        if (id >= 0x8000 && id != MessageId.PLATFORM_GENERAL_RESPONSE && id != MessageId.REGISTER_RESPONSE
                && id != MessageId.SERVER_TIME_RESPONSE) {
            stats.commands.increment();
        }
        if (log.isDebugEnabled()) {
            log.debug("{} 收到 0x{} {} {}", profile.tag(), String.format("%04X", id), MessageId.name(id), msg.getBody());
        }
        try {
            ReplyPolicy.Reply r = replyFor(id);
            switch (r.kind()) {
                case NORMAL -> commands.handle(l, msg);
                case RESULT -> l.reply(msg.getHeader(), r.result());
                case IGNORE -> log.debug("{} 按应答规则不回 0x{}", profile.tag(), String.format("%04X", id));
                case DELAY -> schedule(Duration.ofMillis(r.delayMs()), link -> commands.handle(link, msg));
                case CUSTOM -> {
                    String body = r.customBody() == null ? "" : r.customBody()
                            .replace("{replySerial}", String.format("%04X", msg.getHeader().getSerialNo()))
                            .replace("{replyId}", String.format("%04X", id));
                    l.send(r.customId(), java.util.HexFormat.of().parseHex(body.replaceAll("[^0-9A-Fa-f]", "")));
                }
                case DISCONNECT -> {
                    disconnectReason = "按应答规则收到 0x" + String.format("%04X", id) + " 后断开连接";
                    l.close();
                }
            }
        } catch (RuntimeException ex) {
            // 一条指令处理出错不能让终端掉线
            log.warn("{} 处理 {} 出错：{}", profile.tag(), msg.getHeader(), ex.toString());
        }
    }

    /**
     * 立即报一次位置（报警状态变了、平台要求时），下一次定时上报从现在重新计时
     */
    /** 平台下发的指令（不含应答类消息）按应答规则处理 */
    private ReplyPolicy.Reply replyFor(int id) {
        if (id < 0x8000 || id == MessageId.PLATFORM_GENERAL_RESPONSE || id == MessageId.REGISTER_RESPONSE
                || id == MessageId.SERVER_TIME_RESPONSE) {
            return ReplyPolicy.Reply.NORMAL;
        }
        ReplyPolicy p = context.replies();
        ReplyPolicy.Reply r = p == null ? null : p.decide(profile.phone(), id);
        return r == null ? ReplyPolicy.Reply.NORMAL : r;
    }

    int upgradeResult() {
        ReplyPolicy p = context.replies();
        return p == null ? 0 : p.upgradeResult();
    }

    void reportNow() {
        nextReportAt = now();
    }

    private void report(Jt808Link l, long now) {
        Location loc = buildLocation(true, now);
        if (safety != null) {
            safety.maybeAttach(loc, snapshot, now).ifPresent(this::logSafetyAlarm);
        }
        if (profile.has(Fault.BAD_FRAME) && now >= nextBadFrameAt) {
            nextBadFrameAt = now + timing.badFrameEvery().toMillis();
            int serial = l.sendCorrupted(MessageId.LOCATION, loc);
            log.info("{} 故意发出 1 帧校验码错误的 0x0200（坏帧场景），流水号 {}", profile.tag(), serial);
            return;
        }
        l.send(MessageId.LOCATION, loc);
        stats.locations.increment();
        locationsSent.incrementAndGet();
    }

    private void logSafetyAlarm(SafetyAlarm a) {
        stats.safetyAlarms.increment();
        log.info("{} 主动安全报警：{}，级别 {}，{} 个附件待平台索取", profile.tag(), a.typeName(), a.getLevel(),
                a.getMark().getAttachmentCount());
    }

    /**
     * 补传：断网期间的位置按时间顺序分批用 0x0704 传上去
     */
    private void flushBlindArea(Jt808Link l) {
        int n = blind.size();
        List<LocationBatch> batches = blind.drain(l.version(), l.phone());
        batches.forEach(b -> l.send(MessageId.LOCATION_BATCH, b));
        stats.locations.add(n);
        backfilled.addAndGet(n);
        log.info("{} 补传盲区位置 {} 个（0x0704 类型 1，共 {} 包）", profile.tag(), n, batches.size());
    }

    private Duration reportInterval(long now) {
        if (trackingInterval != null && now < trackingUntil) {
            return trackingInterval;
        }
        return snapshot.accOn() ? settings.reportInterval() : settings.sleepReportInterval();
    }

    // ==================== 位置 ====================

    /**
     * 组一条位置。故障场景（定位无效、漂移、时钟偏差）和终端自己判断的报警（超速、疲劳、紧急、进出区域）都在这里生效。
     *
     * @param report true 是主动上报；false 是查询应答（不推进场景状态）
     */
    Location buildLocation(boolean report, long now) {
        MotionSnapshot s = snapshot;
        long alarm = alarms.evaluate(s, settings, now);
        LatLng p = s.position();
        double speed = s.speedKmh();
        boolean fixed = true;
        int satellites = satelliteBase + (int) Math.round(2 * Math.sin(now / 97_000.0 + profile.vehicleNo()));
        long signal = Math.clamp(signalBase + Math.round(4 * Math.sin(now / 61_000.0 + profile.vehicleNo() * 1.7)), 5, 31);
        if (profile.has(Fault.INVALID_FIX) && inInvalidFixWindow(now)) {
            // 丢星：状态位"未定位"，经纬度在上一个有效值和 0,0 之间交替，速度 0
            fixed = false;
            satellites = 2;
            speed = 0;
            boolean zero = report && zeroNext;
            if (report) {
                zeroNext = !zeroNext;
            }
            p = zero ? new LatLng(0, 0) : lastValid;
        } else {
            lastValid = p;
            zeroNext = false;
        }
        if (report && profile.has(Fault.DRIFT) && now >= nextDriftAt) {
            nextDriftAt = now + timing.driftEvery().toMillis();
            double km = 1 + random.nextDouble() * 2;
            p = GeoMath.offset(p, random.nextInt(360), km * 1000);
            log.info("{} 定位漂移：这个点跳到 {} 公里外，下一个点回来", profile.tag(), String.format("%.1f", km));
        }
        LocalDateTime time = BeijingTime.now();
        if (profile.has(Fault.CLOCK_SKEW)) {
            time = time.plus(timing.clockSkew());
        }
        long status = (s.accOn() ? 1L : 0) | (fixed ? 1L << 1 : 0) | (doorLocked ? 1L << 12 : 0) | 0b11L << 18;
        Location l = new Location();
        if (report && fixed) {
            Optional<AreaAlarmInfo> area = areas.update(p, time);
            if (area.isPresent()) {
                alarm |= AlarmState.bit(AlarmState.AREA);
                l.putExtra(AreaAlarmInfo.ID, area.get());
                log.info("{} {}区域 {}（类型 {}）", profile.tag(), area.get().isEnter() ? "进入" : "离开", area.get().getAreaId(),
                        area.get().getAreaType());
            }
        }
        l.setAlarm(alarm).setStatus(status).setLatitude(p.lat()).setLongitude(p.lng()).setAltitude(altitude)
                .setSpeed(Math.round(speed * 10) / 10.0).setDirection(s.heading()).setTime(time)
                .putExtra(Location.EXTRA_MILEAGE, Math.round(s.mileageKm() * 10))
                .putExtra(Location.EXTRA_FUEL, Math.round(s.fuelLiters() * 10))
                // 记录仪速度来自车速传感器，丢星时 GPS 速度没了它还在
                .putExtra(Location.EXTRA_RECORDER_SPEED, Math.round(s.speedKmh() * recorderFactor * 10))
                .putExtra(Location.EXTRA_NETWORK_SIGNAL, signal)
                .putExtra(Location.EXTRA_SATELLITES, (long) satellites);
        if (alarms.isOverspeed()) {
            l.putExtra(AlarmExtras.Overspeed.ID, new AlarmExtras.Overspeed(AlarmExtras.Overspeed.NONE, 0));
        }
        return l;
    }

    private boolean inInvalidFixWindow(long now) {
        long cycle = timing.invalidFixCycle().toMillis();
        long phase = (now - onlineSince) % cycle;
        return phase >= cycle - timing.invalidFixWindow().toMillis();
    }

    // ==================== 故障场景 ====================

    private void initFaultTimers(long now) {
        // 第一次上线后尽快出现一次，之后按周期
        if (nextOverspeedAt == 0) {
            nextOverspeedAt = now + timing.overspeedEvery().toMillis() / 3;
            nextEmergencyAt = now + timing.emergencyEvery().toMillis() / 5;
            nextBadFrameAt = now + timing.badFrameEvery().toMillis() / 2;
            nextDriftAt = now + timing.driftEvery().toMillis() / 2;
        }
    }

    private void faultTick(long now) {
        if (profile.has(Fault.BACKFILL) && now - onlineSince >= timing.backfillOnline().toMillis()) {
            blindUntil = now + timing.backfillOffline().toMillis();
            disconnect("进入盲区（补传场景）：断网 " + timing.backfillOffline().toSeconds() + " 秒，期间的位置先存在终端里");
        }
        if (profile.has(Fault.OFFLINE) && now - onlineSince >= timing.offlineAfter().toMillis()) {
            offlineForever = true;
            disconnect("离线不连场景：断开连接，之后不再连平台");
        }
        if (profile.has(Fault.OVERSPEED) && now >= nextOverspeedAt) {
            nextOverspeedAt = now + timing.overspeedEvery().toMillis();
            // 比终端限速高 8 ~ 20 km/h：平台改了限速参数，冲的速度跟着变
            int kmh = settings.maxSpeed() + 8 + random.nextInt(13);
            motion.burst(kmh, timing.overspeedBurst().toMillis() / 1000.0);
            log.info("{} 超速场景：行驶时冲到 {} km/h，持续 {} 秒（终端限速 {} km/h）", profile.tag(), kmh,
                    timing.overspeedBurst().toSeconds(), settings.maxSpeed());
        }
        if (profile.has(Fault.FATIGUE)) {
            fatigueTick(now);
        }
        if (profile.has(Fault.EMERGENCY)) {
            emergencyTick(now);
        }
    }

    /**
     * 疲劳驾驶场景：一直不停车直到报疲劳，报警持续一段时间后司机靠边熄火休息，休息够了连续驾驶清零、报警解除
     */
    private void fatigueTick(long now) {
        if (snapshot.continuousDriving() < settings.continuousDrivingLimit().toSeconds()) {
            fatiguedSince = -1;
            return;
        }
        if (fatiguedSince < 0) {
            fatiguedSince = now;
        }
        if (now - fatiguedSince >= timing.fatigueHold().toMillis() && !motion.resting()) {
            double rest = timing.fatigueRest().toMillis() / 1000.0 + 30;
            motion.pullOver(rest);
            log.info("{} 疲劳驾驶场景：报警 {} 秒后司机靠边熄火休息 {} 秒", profile.tag(), timing.fatigueHold().toSeconds(),
                    Math.round(rest));
        }
    }

    /**
     * 紧急报警场景：按下按钮后报警位一直保持，平台 0x8203 确认后清除；一直没人确认，司机过一会儿自己复位
     */
    private void emergencyTick(long now) {
        if (now >= nextEmergencyAt) {
            nextEmergencyAt = now + timing.emergencyEvery().toMillis();
            emergencyPressedAt = now;
            alarms.pressEmergency();
            log.info("{} 紧急报警：司机按下报警按钮（报警位 bit0，平台用 0x8203 确认后清除）", profile.tag());
            reportNow();
        } else if ((alarms.latched() & AlarmState.bit(AlarmState.EMERGENCY)) != 0
                && now - emergencyPressedAt >= timing.emergencyHold().toMillis()) {
            alarms.releaseEmergency();
            log.info("{} 紧急报警：平台 {} 秒内没有确认，司机复位了报警按钮", profile.tag(), timing.emergencyHold().toSeconds());
            reportNow();
        }
    }

    /**
     * 在线循环里断开当前连接（场景要求、平台指令），断开后按正常流程重连
     */
    void disconnect(String reason) {
        disconnectReason = reason;
    }

    // ==================== 离线等待 ====================

    /**
     * 离线时等一段时间：车照常行驶；补传场景下位置按上报间隔缓存起来
     */
    private void waitOffline(Duration duration) throws InterruptedException {
        long until = now() + duration.toMillis();
        while (!stopped) {
            long now = now();
            if (now >= until) {
                return;
            }
            tickMotion(now);
            boolean buffering = everOnline && profile.has(Fault.BACKFILL) && !offlineForever;
            if (buffering && now >= nextReportAt) {
                blind.add(buildLocation(true, now));
                nextReportAt = now + reportInterval(now).toMillis();
            }
            long wake = buffering ? Math.min(until, nextReportAt) : until;
            // 顺便丢掉之前连接残留的事件
            inbox.poll(Math.clamp(wake - now, 1, 1000), TimeUnit.MILLISECONDS);
        }
    }

    /**
     * 握手阶段在连接上等一段时间，连接断了立即返回
     */
    private void pauseOnLink(Jt808Link l, Duration d) throws InterruptedException {
        long until = now() + d.toMillis();
        while (!stopped && now() < until) {
            tickMotion(now());
            TerminalEvent e = inbox.poll(Math.min(1000, Math.max(1, until - now())), TimeUnit.MILLISECONDS);
            if (e instanceof TerminalEvent.Closed c && c.channel() == l.channel()) {
                throw new LinkClosedException();
            }
        }
    }

    /**
     * 等一条符合条件的消息，超时返回空；连接断了抛 {@link LinkClosedException}
     */
    private Optional<Jt808Message> await(Jt808Link l, Predicate<Jt808Message> wanted, Duration timeout) throws InterruptedException {
        long until = now() + timeout.toMillis();
        while (!stopped) {
            long left = until - now();
            if (left <= 0) {
                return Optional.empty();
            }
            TerminalEvent e = inbox.poll(Math.min(left, 1000), TimeUnit.MILLISECONDS);
            tickMotion(now());
            switch (e) {
                case null -> {
                }
                case TerminalEvent.Closed c when c.channel() == l.channel() -> throw new LinkClosedException();
                case TerminalEvent.Inbound in when in.channel() == l.channel() && wanted.test(in.message()) -> {
                    return Optional.of(in.message());
                }
                case TerminalEvent.Inbound in when in.channel() == l.channel() ->
                        log.debug("{} 握手阶段收到 {}，忽略", profile.tag(), in.message().getHeader());
                default -> {
                }
            }
        }
        return Optional.empty();
    }

    private void tickMotion(long now) {
        double dt = (now - lastMotionAt) / 1000.0;
        if (dt > 0) {
            motion.advance(dt);
            snapshot = motion.snapshot();
            lastMotionAt = now;
        }
        if (now - lastSavedAt >= STATE_SAVE_MILLIS) {
            saveState();
            lastSavedAt = now;
        }
    }

    private void saveState() {
        context.vehicleStates().put(profile.phone(), motion.state());
    }

    // ==================== 终端内部的定时任务 ====================

    private record Timer(long at, long seq, Consumer<Jt808Link> task) implements Comparable<Timer> {
        @Override
        public int compareTo(Timer o) {
            return at != o.at ? Long.compare(at, o.at) : Long.compare(seq, o.seq);
        }
    }

    /**
     * 过一段时间在终端线程里执行（升级完成、延迟断开……）。执行时连接已经断了就不执行
     */
    void schedule(Duration delay, Consumer<Jt808Link> task) {
        timers.add(new Timer(now() + delay.toMillis(), timerSeq++, task));
    }

    /**
     * 执行到期的定时任务（包级可见，测试里手动推进）
     */
    void runTimers(long now) {
        while (!timers.isEmpty() && timers.peek().at() <= now) {
            Timer t = timers.poll();
            Jt808Link l = link;
            if (l != null && l.isActive()) {
                t.task().accept(l);
            }
        }
    }

    private long nextTimerAt() {
        return timers.isEmpty() ? Long.MAX_VALUE : timers.peek().at();
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static String registerResult(int result) {
        return switch (result) {
            case RegisterResponse.VEHICLE_REGISTERED -> "车辆已被注册";
            case RegisterResponse.VEHICLE_NOT_FOUND -> "数据库中无该车辆";
            case RegisterResponse.TERMINAL_REGISTERED -> "终端已被注册";
            case RegisterResponse.TERMINAL_NOT_FOUND -> "数据库中无该终端";
            default -> "结果码 " + result;
        };
    }

    /**
     * 握手过程中连接断开，直接跳出到重连
     */
    private static final class LinkClosedException extends RuntimeException {
        LinkClosedException() {
            super(null, null, false, false);
        }
    }

    // ==================== 给 CommandHandler 和测试用的访问器 ====================

    public TerminalProfile profile() {
        return profile;
    }

    SimulatorContext context() {
        return context;
    }

    TerminalSettings settings() {
        return settings;
    }

    AlarmState alarms() {
        return alarms;
    }

    AreaBook areas() {
        return areas;
    }

    MediaSessions media() {
        return media;
    }

    SafetyAlarmGenerator safety() {
        return safety;
    }

    BlindAreaBuffer blind() {
        return blind;
    }

    MotionSnapshot snapshot() {
        return snapshot;
    }

    void track(Duration interval, Duration valid) {
        trackingInterval = interval;
        trackingUntil = now() + valid.toMillis();
        reportNow();
    }

    void stopTracking() {
        trackingInterval = null;
        trackingUntil = 0;
    }

    boolean doorLocked() {
        return doorLocked;
    }

    void doorLocked(boolean locked) {
        this.doorLocked = locked;
    }

    String firmware() {
        return firmware;
    }

    void firmware(String version) {
        this.firmware = version;
    }

    /**
     * 连接里的链路（测试注入）
     */
    void attach(Jt808Link l) {
        this.link = l;
    }

    /**
     * 原样发一帧报文（报文工作台用）。不在线返回 false
     */
    public boolean sendWire(byte[] frame) {
        Jt808Link l = link;
        if (l == null || !online || !l.isActive()) {
            return false;
        }
        l.sendWire(frame, listener);
        return true;
    }

    /** 当前位置、速度、所在路线 */
    public MotionSnapshot motionSnapshot() {
        return snapshot;
    }

    /** 本地保存的鉴权码，没有返回 null */
    public String authCode() {
        return authCodes.get(profile.phone());
    }

    private void status(EngineListener.Status s, String detail) {
        try {
            listener.status(profile.phone(), s, detail);
        } catch (RuntimeException ignored) {
            // 监听方出错不影响终端
        }
    }

    public boolean isOnline() {
        return online;
    }

    public long locationsSent() {
        return locationsSent.get();
    }

    public long backfilled() {
        return backfilled.get();
    }
}
