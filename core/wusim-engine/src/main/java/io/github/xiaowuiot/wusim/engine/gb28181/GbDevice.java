package io.github.xiaowuiot.wusim.engine.gb28181;

import io.github.xiaowuiot.protocol.gb28181.manscdp.MansMessage;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Manscdp;
import io.github.xiaowuiot.protocol.gb28181.manscdp.ManscdpXml;
import io.github.xiaowuiot.protocol.gb28181.manscdp.PtzCmd;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import io.github.xiaowuiot.protocol.gb28181.sdp.Sdp;
import io.github.xiaowuiot.protocol.gb28181.sip.CSeq;
import io.github.xiaowuiot.protocol.gb28181.sip.DigestAuth;
import io.github.xiaowuiot.protocol.gb28181.sip.SipAddress;
import io.github.xiaowuiot.protocol.gb28181.sip.SipCodec;
import io.github.xiaowuiot.protocol.gb28181.sip.SipFrameDecoder;
import io.github.xiaowuiot.protocol.gb28181.sip.SipHeaders;
import io.github.xiaowuiot.protocol.gb28181.sip.SipIds;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;
import io.github.xiaowuiot.protocol.gb28181.sip.Via;
import io.github.xiaowuiot.wusim.engine.EngineListener;
import io.github.xiaowuiot.wusim.engine.jt808.Backoff;
import io.github.xiaowuiot.wusim.engine.motion.MotionSnapshot;
import io.github.xiaowuiot.wusim.engine.motion.Polyline;
import io.github.xiaowuiot.wusim.engine.motion.VehicleMotion;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.DatagramPacket;
import io.netty.channel.socket.nio.NioDatagramChannel;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一台模拟的 GB/T 28181 设备（IPC / NVR）：一个 SIP 用户代理。
 * <ul>
 *   <li>注册（401 摘要认证）、到期前刷新、停止时注销；心跳，连续失败后重新注册</li>
 *   <li>应答平台的目录、设备信息、设备状态查询（目录按配置分包）</li>
 *   <li>移动位置订阅：按平台给的间隔发 NOTIFY，位置沿内置路线走</li>
 *   <li>点播：按 SDP 推 PS/RTP（{@link GbStream}），收到 BYE 停；也能由设备侧挂断</li>
 *   <li>云台控制：解析 PTZCmd 写进日志，画面上显示</li>
 * </ul>
 * 所有 SIP 处理都在这台设备自己的虚拟线程里串行进行（收到的报文先放进队列），不用加锁；推流在各自的虚拟线程里。
 */
@Slf4j
public final class GbDevice {

    /** 设备日志里的一行 */
    public record Note(long time, String text, boolean error) {
    }

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    /** 收到 200 OK 后等 ACK 的时间，超时也开始推（有的平台 ACK 丢了） */
    private static final long ACK_WAIT_MILLIS = 3000;
    private static final int MAX_NOTES = 60;
    private static final int MAX_SIP = 40;
    private static final String USER_AGENT = "Wusim";
    private static final DateTimeFormatter GB_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final GbConfig cfg;
    private final Bootstrap bootstrap;
    private final EngineListener listener;
    private final VehicleStateStore states;
    private final VehicleMotion motion;
    private final String ffmpeg;
    private final Backoff backoff = new Backoff(Duration.ofSeconds(2), Duration.ofSeconds(60));
    private final BlockingQueue<Object> inbox = new LinkedBlockingQueue<>(4096);
    private final Deque<Note> notes = new ArrayDeque<>();
    private final Deque<Map<String, Object>> recentSip = new ArrayDeque<>();
    private final AtomicLong sn = new AtomicLong(1);

    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final Map<String, Invite> invites = new ConcurrentHashMap<>();
    /** 自己发出去、等应答的请求：Call-ID + CSeq → 用途 */
    private final Map<String, Pending> pending = new HashMap<>();
    /** 每个通道最近的云台指令（画面角标） */
    private final Map<String, String> ptzLabels = new ConcurrentHashMap<>();

    private volatile boolean stopped;
    private volatile Thread thread;
    private volatile Channel channel;
    private volatile InetSocketAddress server;
    private volatile String localIp = "127.0.0.1";
    private volatile int localPort;
    private volatile String regState = "idle";
    private volatile long registeredAt;
    private volatile long expiresAt;
    private volatile long lastKeepaliveOk;
    private volatile String platformTime;

    // 注册（只在设备线程里读写）
    private final String regCallId = SipIds.hex(12);
    private final String regTag = SipIds.tag();
    private long regCseq;
    private Map<String, String> challenge;
    private int authTries;
    private boolean registered;
    private long nextRegisterAt;
    private long refreshAt;
    private long nextKeepaliveAt;
    private int keepaliveMisses;
    private long lastMotionAt;
    private long lastSavedAt;

    private enum Kind { REGISTER, UNREGISTER, KEEPALIVE, OTHER }

    private record Pending(Kind kind, long deadline) {
    }

    private record Inbound(SipMessage msg, InetSocketAddress from) {
    }

    private enum Closed { INSTANCE }

    /** 一个移动位置订阅（平台 → 设备的 SUBSCRIBE 对话） */
    private static final class Subscription {
        final String callId;
        final String platformAddr;
        final String deviceAddr;
        final String target;
        final String deviceId;
        volatile int interval;
        volatile long expiresAt;
        long nextAt;
        long cseq = 1;
        volatile long sent;

        Subscription(String callId, String platformAddr, String deviceAddr, String target, String deviceId) {
            this.callId = callId;
            this.platformAddr = platformAddr;
            this.deviceAddr = deviceAddr;
            this.target = target;
            this.deviceId = deviceId;
        }
    }

    /** 一个点播对话 */
    private static final class Invite {
        final String callId;
        final String channelId;
        /** 设备这边的地址（INVITE 的 To 加上我们的 tag） */
        final String deviceAddr;
        /** 平台那边的地址（INVITE 的 From） */
        final String platformAddr;
        final String target;
        final GbStream stream;
        final long answeredAt = System.currentTimeMillis();
        long cseq = 1;

        Invite(String callId, String channelId, String deviceAddr, String platformAddr, String target, GbStream stream) {
            this.callId = callId;
            this.channelId = channelId;
            this.deviceAddr = deviceAddr;
            this.platformAddr = platformAddr;
            this.target = target;
            this.stream = stream;
        }
    }

    /**
     * @param route  移动位置沿这条路线走
     * @param ffmpeg ffmpeg 可执行文件（推本地视频文件用），null 用 PATH 里的
     */
    public GbDevice(GbConfig cfg, Polyline route, Bootstrap bootstrap, VehicleStateStore states, EngineListener listener,
                    String ffmpeg) {
        this.cfg = cfg;
        this.bootstrap = bootstrap;
        this.states = states;
        this.listener = listener == null ? EngineListener.NONE : listener;
        this.ffmpeg = ffmpeg;
        this.motion = new VehicleMotion(route, new SplittableRandom(cfg.deviceId().hashCode()));
        states.get(cfg.deviceId()).ifPresent(motion::restore);
    }

    // ================================================================ 生命周期

    public void start(Duration delay) {
        thread = Thread.ofVirtual().name("gb-" + cfg.deviceId()).start(() -> run(delay));
    }

    /** 停止：结束点播和订阅，注销，断开 */
    public void stop() {
        stopped = true;
        inbox.offer(Closed.INSTANCE);
    }

    public void join(Duration timeout) throws InterruptedException {
        Thread t = thread;
        if (t != null) {
            t.join(timeout);
        }
    }

    public GbConfig config() {
        return cfg;
    }

    public String deviceId() {
        return cfg.deviceId();
    }

    private void run(Duration delay) {
        lastMotionAt = System.currentTimeMillis();
        try {
            sleepDriving(delay == null ? Duration.ZERO : delay);
            while (!stopped) {
                session();
                if (!stopped) {
                    sleepDriving(backoff.next());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.error("国标设备 {} 线程异常退出", cfg.deviceId(), e);
            note("线程异常退出：" + e, true);
        } finally {
            invites.values().forEach(i -> i.stream.stop());
            invites.clear();
            subscriptions.clear();
            Channel ch = channel;
            if (ch != null) {
                ch.close();
            }
            channel = null;
            regState = "idle";
            states.put(cfg.deviceId(), motion.state());
            status(EngineListener.Status.STOPPED, null);
        }
    }

    private void session() throws InterruptedException {
        status(EngineListener.Status.CONNECTING, cfg.serverHost() + ":" + cfg.serverPort() + "/" + cfg.transportName());
        try {
            server = new InetSocketAddress(cfg.serverHost(), cfg.serverPort());
            if (server.isUnresolved()) {
                throw new IOException("解析不了地址 " + cfg.serverHost());
            }
            localIp = cfg.localIp() != null && !cfg.localIp().isBlank() ? cfg.localIp() : outboundIp(server);
            channel = open().get(10, TimeUnit.SECONDS);
            localPort = ((InetSocketAddress) channel.localAddress()).getPort();
        } catch (Exception e) {
            Throwable c = e instanceof java.util.concurrent.ExecutionException ? e.getCause() : e;
            String msg = "连接平台 " + cfg.serverHost() + ":" + cfg.serverPort() + " 失败：" + c.getMessage();
            note(msg, true);
            status(EngineListener.Status.OFFLINE, msg);
            return;
        }
        inbox.removeIf(o -> o instanceof Inbound);
        registered = false;
        challenge = null;
        authTries = 0;
        nextRegisterAt = 0;
        pending.clear();
        try {
            loop();
        } finally {
            Channel ch = channel;
            if (stopped) {
                shutdown();
            }
            if (ch != null) {
                ch.close();
            }
            channel = null;
            registered = false;
            regState = "idle";
        }
    }

    private void loop() throws InterruptedException {
        while (!stopped) {
            Channel ch = channel;
            if (ch == null || !ch.isActive()) {
                if (!stopped) {
                    note("信令连接断开，稍后重连", true);
                    status(EngineListener.Status.OFFLINE, "信令连接断开");
                }
                return;
            }
            long now = System.currentTimeMillis();
            tickMotion(now);
            if (!registered && nextRegisterAt >= 0 && now >= nextRegisterAt && !hasPending(Kind.REGISTER)) {
                register(false);
            }
            if (registered && now >= refreshAt && !cfg.has(GbFault.NO_REFRESH) && !hasPending(Kind.REGISTER)) {
                register(true);
            }
            if (registered && now >= expiresAt && cfg.has(GbFault.NO_REFRESH)) {
                // 不刷新：到期就当自己掉线，等平台处理；过一个周期再重新注册
                registered = false;
                regState = "expired";
                note("注册已到期（异常开关：不刷新注册）", true);
                status(EngineListener.Status.OFFLINE, "注册已到期，没有刷新");
                nextRegisterAt = now + cfg.expires().toMillis();
            }
            if (registered && now >= nextKeepaliveAt) {
                nextKeepaliveAt = now + cfg.heartbeat().toMillis();
                if (!cfg.has(GbFault.NO_KEEPALIVE)) {
                    keepalive();
                }
            }
            notifyPositions(now);
            startLateStreams(now);
            expirePending(now);
            Object o = inbox.poll(Math.clamp(nextWake(now) - now, 1, 500), TimeUnit.MILLISECONDS);
            if (o == Closed.INSTANCE) {
                if (stopped) {
                    return;
                }
                continue;
            }
            if (o instanceof Inbound in) {
                try {
                    if (in.msg() instanceof SipRequest r) {
                        onRequest(r, in.from());
                    } else {
                        onResponse((SipResponse) in.msg());
                    }
                } catch (RuntimeException e) {
                    note("处理报文出错：" + e.getMessage(), true);
                    log.warn("国标设备 {} 处理报文出错", cfg.deviceId(), e);
                }
            } else if (o instanceof Runnable task) {
                task.run();
            }
        }
    }

    private long nextWake(long now) {
        long w = now + 500;
        if (!registered && nextRegisterAt > 0) {
            w = Math.min(w, nextRegisterAt);
        }
        for (Subscription s : subscriptions.values()) {
            w = Math.min(w, s.nextAt);
        }
        return w;
    }

    /** 停止时：挂断点播、注销（等一下应答） */
    private void shutdown() {
        for (Invite i : new ArrayList<>(invites.values())) {
            sendBye(i);
            i.stream.stop();
        }
        invites.clear();
        subscriptions.clear();
        if (registered) {
            register(false, true);
            long until = System.currentTimeMillis() + 1500;
            while (System.currentTimeMillis() < until && hasPending(Kind.UNREGISTER)) {
                try {
                    Object o = inbox.poll(100, TimeUnit.MILLISECONDS);
                    if (o instanceof Inbound in && in.msg() instanceof SipResponse r) {
                        onResponse(r);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    // ================================================================ 注册

    private void register(boolean refresh) {
        register(refresh, false);
    }

    private void register(boolean refresh, boolean unregister) {
        regCseq++;
        SipRequest r = new SipRequest(SipRequest.REGISTER, "sip:" + cfg.platformId() + "@" + cfg.domain());
        r.addHeader(SipHeaders.VIA, via());
        r.addHeader(SipHeaders.FROM, "<sip:" + cfg.deviceId() + "@" + cfg.domain() + ">;tag=" + regTag);
        r.addHeader(SipHeaders.TO, "<sip:" + cfg.deviceId() + "@" + cfg.domain() + ">");
        r.addHeader(SipHeaders.CALL_ID, regCallId);
        r.addHeader(SipHeaders.CSEQ, regCseq + " REGISTER");
        r.addHeader(SipHeaders.CONTACT, contact(cfg.deviceId()));
        r.addHeader(SipHeaders.MAX_FORWARDS, 70);
        r.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        r.addHeader(SipHeaders.EXPIRES, unregister ? 0 : cfg.expires().toSeconds());
        if ("2022".equals(cfg.version()) && cfg.versionHeader() != null && !cfg.versionHeader().isBlank()
                && cfg.versionValue() != null && !cfg.versionValue().isBlank()) {
            r.addHeader(cfg.versionHeader().trim(), cfg.versionValue().trim());
        }
        if (challenge != null) {
            r.addHeader(SipHeaders.AUTHORIZATION, authorization());
        }
        r.body(null, null);
        if (!refresh && !unregister) {
            regState = "registering";
            status(EngineListener.Status.REGISTERING, null);
        }
        sendRequest(r, unregister ? Kind.UNREGISTER : Kind.REGISTER);
    }

    private String authorization() {
        String realm = challenge.getOrDefault("realm", cfg.domain());
        String nonce = challenge.getOrDefault("nonce", "");
        String alg = cfg.algorithm() != null ? cfg.algorithm() : challenge.getOrDefault("algorithm", DigestAuth.MD5);
        String uri = "sip:" + cfg.platformId() + "@" + cfg.domain();
        String password = cfg.has(GbFault.WRONG_PASSWORD) ? cfg.password() + "-wrong" : cfg.password();
        String qop = challenge.get("qop");
        if (qop != null && qop.toLowerCase(Locale.ROOT).contains("auth")) {
            String cnonce = SipIds.hex(8);
            String nc = "00000001";
            String resp = DigestAuth.response(alg, cfg.deviceId(), realm, password, nonce, "REGISTER", uri, "auth", nc, cnonce);
            return "Digest username=\"" + cfg.deviceId() + "\",realm=\"" + realm + "\",nonce=\"" + nonce + "\",uri=\"" + uri
                    + "\",response=\"" + resp + "\",algorithm=" + alg + ",qop=auth,nc=" + nc + ",cnonce=\"" + cnonce + "\""
                    + (challenge.containsKey("opaque") ? ",opaque=\"" + challenge.get("opaque") + "\"" : "");
        }
        String a = DigestAuth.authorization(alg, cfg.deviceId(), realm, password, nonce, "REGISTER", uri);
        return challenge.containsKey("opaque") ? a + ",opaque=\"" + challenge.get("opaque") + "\"" : a;
    }

    private void onRegisterResponse(SipResponse r, boolean unregister) {
        long now = System.currentTimeMillis();
        if (r.isProvisional()) {
            return;
        }
        if (unregister) {
            note("已注销（" + r.status() + "）", false);
            return;
        }
        if (r.status() == SipResponse.UNAUTHORIZED) {
            String www = r.header(SipHeaders.WWW_AUTHENTICATE);
            if (www == null) {
                registerFailed("平台回 401 但没有 WWW-Authenticate", now);
                return;
            }
            Map<String, String> c = DigestAuth.parse(www);
            boolean stale = "true".equalsIgnoreCase(c.get("stale"));
            if (++authTries > 2 && !stale) {
                registerFailed("认证没通过（连续 401，检查注册密码" + (cfg.has(GbFault.WRONG_PASSWORD) ? "；异常开关：密码错" : "") + "）", now);
                return;
            }
            challenge = c;
            regState = "authenticating";
            status(EngineListener.Status.AUTHENTICATING, "算法 " + (cfg.algorithm() != null ? cfg.algorithm() + "（强制）" : c.getOrDefault("algorithm", "MD5")));
            register(registered);
            return;
        }
        if (r.status() == SipResponse.FORBIDDEN) {
            registerFailed("注册被拒 403 " + r.reason() + "（密码错、设备停用或平台不允许自动接入）", now);
            return;
        }
        if (!r.isSuccess()) {
            registerFailed("注册失败 " + r.status() + " " + r.reason(), now);
            return;
        }
        authTries = 0;
        int expires = r.expires();
        long secs = expires > 0 ? expires : cfg.expires().toSeconds();
        String date = r.header(SipHeaders.DATE);
        if (date != null) {
            platformTime = date;
        }
        boolean first = !registered;
        registered = true;
        registeredAt = first ? now : registeredAt;
        expiresAt = now + secs * 1000;
        refreshAt = now + secs * 1000 * 2 / 3;
        regState = "registered";
        backoff.reset();
        if (first) {
            keepaliveMisses = 0;
            nextKeepaliveAt = now + 500;
            note("注册成功（有效期 " + secs + " 秒" + (date != null ? "，平台时间 " + date : "") + "）", false);
            status(EngineListener.Status.ONLINE, cfg.transportName() + " · " + cfg.version());
        } else {
            note("注册已刷新（有效期 " + secs + " 秒）", false);
        }
    }

    private void registerFailed(String why, long now) {
        registered = false;
        challenge = null;
        authTries = 0;
        regState = "failed";
        note(why, true);
        status(EngineListener.Status.OFFLINE, why);
        nextRegisterAt = now + backoff.next().toMillis();
    }

    // ================================================================ 心跳

    private void keepalive() {
        XmlNode body = Manscdp.notify(Manscdp.KEEPALIVE, sn.getAndIncrement(), cfg.deviceId(), XmlNode.text("Status", "OK"));
        sendRequest(message(body), Kind.KEEPALIVE);
    }

    private void onKeepaliveResponse(SipResponse r) {
        if (r.isProvisional()) {
            return;
        }
        if (r.isSuccess()) {
            keepaliveMisses = 0;
            lastKeepaliveOk = System.currentTimeMillis();
            return;
        }
        keepaliveFailed("心跳被拒 " + r.status() + " " + r.reason());
    }

    private void keepaliveFailed(String why) {
        keepaliveMisses++;
        if (keepaliveMisses >= cfg.heartbeatTimeouts()) {
            note(why + "，已连续 " + keepaliveMisses + " 次，重新注册", true);
            registered = false;
            challenge = null;
            keepaliveMisses = 0;
            nextRegisterAt = System.currentTimeMillis();
            status(EngineListener.Status.REGISTERING, "心跳失败，重新注册");
        } else {
            note(why + "（第 " + keepaliveMisses + " 次）", true);
        }
    }

    // ================================================================ 收到的请求

    private void onRequest(SipRequest req, InetSocketAddress from) {
        switch (req.method()) {
            case SipRequest.MESSAGE -> onMessage(req, from);
            case SipRequest.SUBSCRIBE -> onSubscribe(req, from);
            case SipRequest.INVITE -> onInvite(req, from);
            case SipRequest.ACK -> onAck(req);
            case SipRequest.BYE -> onBye(req, from);
            case SipRequest.CANCEL -> respond(req, from, SipResponse.OK, null);
            case SipRequest.OPTIONS, SipRequest.INFO, SipRequest.NOTIFY -> respond(req, from, SipResponse.OK, null);
            default -> {
                respond(req, from, 501, null);
                note("不支持的请求 " + req.method() + "，回 501", true);
            }
        }
    }

    private void onMessage(SipRequest req, InetSocketAddress from) {
        respond(req, from, SipResponse.OK, null);
        if (!req.hasBody()) {
            return;
        }
        MansMessage m;
        try {
            m = MansMessage.parse(req.body());
        } catch (RuntimeException e) {
            note("MANSCDP 解析失败：" + e.getMessage(), true);
            return;
        }
        String type = m.rootType() + "/" + m.cmdType();
        switch (type) {
            case "Query/Catalog" -> replyCatalog(m);
            case "Query/DeviceInfo" -> replyDeviceInfo(m);
            case "Query/DeviceStatus" -> replyDeviceStatus(m);
            case "Control/DeviceControl" -> onControl(m);
            default -> note("收到 " + type + "（SN " + m.sn() + "），不应答", false);
        }
    }

    private void replyCatalog(MansMessage q) {
        List<GbConfig.Channel> list = cfg.channels();
        int per = cfg.catalogPerPacket();
        int packets = (list.size() + per - 1) / per;
        int send = cfg.has(GbFault.CATALOG_DROP) && packets > 0 ? packets - 1 : packets;
        MotionSnapshot s = motion.snapshot();
        for (int p = 0; p < send; p++) {
            List<XmlNode> items = new ArrayList<>();
            for (int i = p * per; i < Math.min(list.size(), (p + 1) * per); i++) {
                items.add(catalogItem(list.get(i), s));
            }
            XmlNode deviceList = new XmlNode("DeviceList", null, Map.of("Num", String.valueOf(items.size())), items);
            XmlNode body = Manscdp.response(Manscdp.CATALOG, q.sn(), cfg.deviceId(),
                    XmlNode.text("SumNum", list.size()), deviceList);
            sendRequest(message(body), Kind.OTHER);
        }
        note("回目录：" + list.size() + " 个通道，" + send + " 包" + (send < packets ? "（异常开关：少发 1 包）" : ""), send < packets);
    }

    private XmlNode catalogItem(GbConfig.Channel c, MotionSnapshot s) {
        return XmlNode.of("Item",
                XmlNode.text("DeviceID", c.id()),
                XmlNode.text("Name", c.name()),
                XmlNode.text("Manufacturer", USER_AGENT),
                XmlNode.text("Model", "Wusim-IPC"),
                XmlNode.text("Owner", "Owner"),
                XmlNode.text("CivilCode", cfg.deviceId().substring(0, 6)),
                XmlNode.text("Address", "Address"),
                XmlNode.text("Parental", 0),
                XmlNode.text("ParentID", cfg.deviceId()),
                XmlNode.text("SafetyWay", 0),
                XmlNode.text("RegisterWay", 1),
                XmlNode.text("Secrecy", 0),
                XmlNode.text("Status", c.online() ? "ON" : "OFF"),
                XmlNode.text("Longitude", String.format(Locale.ROOT, "%.6f", s.position().lng())),
                XmlNode.text("Latitude", String.format(Locale.ROOT, "%.6f", s.position().lat())),
                XmlNode.of("Info", XmlNode.text("PTZType", c.ptzType())));
    }

    private void replyDeviceInfo(MansMessage q) {
        XmlNode body = Manscdp.response(Manscdp.DEVICE_INFO, q.sn(), cfg.deviceId(),
                XmlNode.text("DeviceName", cfg.name()),
                XmlNode.text("Result", "OK"),
                XmlNode.text("Manufacturer", USER_AGENT),
                XmlNode.text("Model", cfg.channels().size() > 1 ? "Wusim-NVR" : "Wusim-IPC"),
                XmlNode.text("Firmware", "V" + cfg.version()),
                XmlNode.text("Channel", cfg.channels().size()));
        sendRequest(message(body), Kind.OTHER);
        note("回设备信息", false);
    }

    private void replyDeviceStatus(MansMessage q) {
        XmlNode body = Manscdp.response(Manscdp.DEVICE_STATUS, q.sn(), cfg.deviceId(),
                XmlNode.text("Result", "OK"),
                XmlNode.text("Online", "ONLINE"),
                XmlNode.text("Status", "OK"),
                XmlNode.text("Encode", "ON"),
                XmlNode.text("Record", "OFF"),
                XmlNode.text("DeviceTime", LocalDateTime.now().format(GB_TIME)));
        sendRequest(message(body), Kind.OTHER);
        note("回设备状态", false);
    }

    private void onControl(MansMessage m) {
        String hex = m.root().childText("PTZCmd");
        String target = m.deviceId();
        if (hex == null || hex.isBlank()) {
            List<String> keys = new ArrayList<>();
            for (XmlNode c : m.root().children()) {
                if (!List.of("CmdType", "SN", "DeviceID").contains(c.name())) {
                    keys.add(c.name() + (c.text() == null || c.text().isBlank() ? "" : "=" + c.text()));
                }
            }
            note("设备控制 " + target + "：" + String.join("，", keys), false);
            return;
        }
        try {
            PtzCmd cmd = PtzCmd.parse(hex);
            String text = Ptz.describe(cmd);
            String label = Ptz.label(cmd);
            if (label == null) {
                ptzLabels.remove(target);
            } else {
                ptzLabels.put(target, label);
            }
            note("云台 " + target + "：" + text + "（" + hex.toUpperCase(Locale.ROOT) + "）", false);
        } catch (RuntimeException e) {
            note("云台指令解析失败：" + hex + "（" + e.getMessage() + "）", true);
        }
    }

    private void onSubscribe(SipRequest req, InetSocketAddress from) {
        String event = req.header(SipHeaders.EVENT);
        int expires = req.expires();
        String callId = req.callId();
        Subscription existing = subscriptions.get(callId);
        String toTag = existing != null ? SipAddress.parse(existing.deviceAddr).tag() : SipIds.tag();
        SipResponse ok = req.createResponse(SipResponse.OK, null, toTag);
        ok.addHeader(SipHeaders.EXPIRES, Math.max(expires, 0));
        ok.addHeader(SipHeaders.CONTACT, contact(cfg.deviceId()));
        ok.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        ok.body(null, null);
        sendResponse(ok, from);
        MansMessage q = null;
        if (req.hasBody()) {
            try {
                q = MansMessage.parse(req.body());
            } catch (RuntimeException e) {
                note("订阅正文解析失败：" + e.getMessage(), true);
            }
        }
        boolean position = q != null ? Manscdp.MOBILE_POSITION.equals(q.cmdType())
                : existing != null || event != null && event.toLowerCase(Locale.ROOT).startsWith("presence");
        if (!position) {
            note("收到订阅 " + (q == null ? event : q.cmdType()) + "（有效期 " + expires + " 秒），只回 200", false);
            return;
        }
        if (expires == 0) {
            if (subscriptions.remove(callId) != null) {
                note("移动位置订阅已取消", false);
            }
            return;
        }
        long now = System.currentTimeMillis();
        int interval = 5;
        if (q != null) {
            Integer iv = q.root().childInt("Interval");
            if (iv != null && iv > 0) {
                interval = iv;
            }
        } else if (existing != null) {
            interval = existing.interval;
        }
        Subscription s = existing;
        if (s == null) {
            String to = req.header(SipHeaders.TO);
            String deviceAddr = SipAddress.parse(to).tag() == null ? to + ";tag=" + toTag : to;
            String contact = req.header(SipHeaders.CONTACT);
            String target = contact != null ? SipAddress.parse(contact).uri().toString() : "sip:" + cfg.platformId() + "@" + cfg.domain();
            s = new Subscription(callId, req.header(SipHeaders.FROM), deviceAddr, target,
                    cfg.positionByChannel() ? cfg.channels().get(0).id() : cfg.deviceId());
            s.nextAt = now + 300;
            subscriptions.put(callId, s);
            note("移动位置订阅：每 " + interval + " 秒，有效期 " + expires + " 秒", false);
        } else {
            note("移动位置订阅已续订（每 " + interval + " 秒，有效期 " + expires + " 秒）", false);
        }
        s.interval = interval;
        s.expiresAt = now + expires * 1000L;
    }

    private void notifyPositions(long now) {
        for (Iterator<Subscription> it = subscriptions.values().iterator(); it.hasNext(); ) {
            Subscription s = it.next();
            if (now >= s.expiresAt) {
                it.remove();
                note("移动位置订阅已到期", false);
                continue;
            }
            if (now < s.nextAt || !registered) {
                continue;
            }
            s.nextAt = now + s.interval * 1000L;
            MotionSnapshot p = motion.snapshot();
            XmlNode body = Manscdp.notify(Manscdp.MOBILE_POSITION, sn.getAndIncrement(), s.deviceId,
                    XmlNode.text("Time", LocalDateTime.now().format(GB_TIME)),
                    XmlNode.text("Longitude", String.format(Locale.ROOT, "%.6f", p.position().lng())),
                    XmlNode.text("Latitude", String.format(Locale.ROOT, "%.6f", p.position().lat())),
                    XmlNode.text("Speed", String.format(Locale.ROOT, "%.1f", p.speedKmh())),
                    XmlNode.text("Direction", p.heading()),
                    XmlNode.text("Altitude", 0));
            SipRequest r = new SipRequest(SipRequest.NOTIFY, s.target);
            r.addHeader(SipHeaders.VIA, via());
            r.addHeader(SipHeaders.FROM, s.deviceAddr);
            r.addHeader(SipHeaders.TO, s.platformAddr);
            r.addHeader(SipHeaders.CALL_ID, s.callId);
            r.addHeader(SipHeaders.CSEQ, (++s.cseq) + " NOTIFY");
            r.addHeader(SipHeaders.CONTACT, contact(cfg.deviceId()));
            r.addHeader(SipHeaders.MAX_FORWARDS, 70);
            r.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
            r.addHeader(SipHeaders.EVENT, "presence");
            r.addHeader(SipHeaders.SUBSCRIPTION_STATE, "active;expires=" + Math.max(0, (s.expiresAt - now) / 1000));
            r.body(ManscdpXml.CONTENT_TYPE, encodeXml(body));
            sendRequest(r, Kind.OTHER);
            s.sent++;
        }
    }

    private void onInvite(SipRequest req, InetSocketAddress from) {
        String channelId = SipAddress.parse(req.header(SipHeaders.TO)).user();
        if (channelId == null || cfg.channel(channelId) == null && !cfg.deviceId().equals(channelId)) {
            respond(req, from, SipResponse.NOT_FOUND, null);
            note("点播的通道 " + channelId + " 不存在，回 404", true);
            return;
        }
        if (cfg.channel(channelId) == null) {
            channelId = cfg.channels().get(0).id();
        }
        if (cfg.has(GbFault.REJECT_INVITE)) {
            respond(req, from, SipResponse.BUSY_HERE, null);
            note("点播 " + channelId + " 已按异常开关拒绝（486）", true);
            return;
        }
        Invite same = invites.get(req.callId());
        if (same != null) {
            // 重传的 INVITE：再回一次同样的 200
            answerInvite(req, from, same);
            return;
        }
        Sdp offer;
        try {
            offer = Sdp.parse(req.body());
        } catch (RuntimeException e) {
            respond(req, from, SipResponse.BAD_REQUEST, null);
            note("点播的 SDP 解析失败：" + e.getMessage(), true);
            return;
        }
        String ip = offer.connectionAddress();
        int port = offer.mediaPort();
        if (ip == null || port <= 0) {
            respond(req, from, SipResponse.BAD_REQUEST, null);
            note("点播的 SDP 里没有收流地址", true);
            return;
        }
        // 同一个通道再次点播：结束旧的
        for (Invite old : new ArrayList<>(invites.values())) {
            if (old.channelId.equals(channelId)) {
                old.stream.stop();
                invites.remove(old.callId);
                note("通道 " + channelId + " 重新点播，结束旧会话", false);
            }
        }
        respond(req, from, SipResponse.TRYING, null);
        String ssrc = offer.ssrc();
        if (ssrc == null || ssrc.isBlank()) {
            ssrc = subjectSsrc(req.header(SipHeaders.SUBJECT));
        }
        GbStream.Spec spec = new GbStream.Spec(req.callId(), channelId, new InetSocketAddress(ip, port), offer.transport(), ssrc);
        String ch = channelId;
        GbStream stream;
        try {
            stream = new GbStream(spec, localIp, () -> videoSource(ch), cfg.has(GbFault.WRONG_SSRC), cfg.has(GbFault.STREAM_BREAK),
                    t -> note(t, true));
        } catch (IOException e) {
            respond(req, from, SipResponse.SERVER_ERROR, null);
            note("点播占本地端口失败：" + e.getMessage(), true);
            return;
        }
        String toTag = SipIds.tag();
        String to = req.header(SipHeaders.TO);
        String deviceAddr = SipAddress.parse(to).tag() == null ? to + ";tag=" + toTag : to;
        String contact = req.header(SipHeaders.CONTACT);
        String target = contact != null ? SipAddress.parse(contact).uri().toString() : "sip:" + cfg.platformId() + "@" + cfg.domain();
        Invite inv = new Invite(req.callId(), channelId, deviceAddr, req.header(SipHeaders.FROM), target, stream);
        invites.put(req.callId(), inv);
        answerInvite(req, from, inv);
        note("点播 " + channelId + " → " + ip + ":" + port + "（" + offer.transport().name() + "，SSRC " + ssrc + "）"
                + (cfg.has(GbFault.NO_STREAM) ? "，异常开关：不推流" : ""), cfg.has(GbFault.NO_STREAM));
    }

    private void answerInvite(SipRequest req, InetSocketAddress from, Invite inv) {
        GbStream.Spec spec = inv.stream.spec();
        StringBuilder sdp = new StringBuilder()
                .append("v=0\r\n")
                .append("o=").append(inv.channelId).append(" 0 0 IN IP4 ").append(localIp).append("\r\n")
                .append("s=Play\r\n")
                .append("c=IN IP4 ").append(localIp).append("\r\n")
                .append("t=0 0\r\n");
        if (spec.transport() == MediaTransport.UDP) {
            sdp.append("m=video ").append(inv.stream.localPort()).append(" RTP/AVP 96\r\n");
        } else {
            sdp.append("m=video ").append(inv.stream.localPort()).append(" TCP/RTP/AVP 96\r\n");
            sdp.append("a=setup:").append(spec.transport() == MediaTransport.TCP_PASSIVE ? "active" : "passive").append("\r\n");
            sdp.append("a=connection:new\r\n");
        }
        sdp.append("a=sendonly\r\n")
                .append("a=rtpmap:96 PS/90000\r\n")
                .append("y=").append(spec.ssrc() == null ? "" : spec.ssrc()).append("\r\n")
                .append("f=\r\n");
        SipResponse ok = req.createResponse(SipResponse.OK, null, SipAddress.parse(inv.deviceAddr).tag());
        ok.addHeader(SipHeaders.CONTACT, contact(inv.channelId));
        ok.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        ok.body("APPLICATION/SDP", sdp.toString().getBytes(StandardCharsets.UTF_8));
        sendResponse(ok, from);
    }

    private void onAck(SipRequest req) {
        Invite inv = invites.get(req.callId());
        if (inv == null) {
            return;
        }
        startStream(inv);
    }

    private void startLateStreams(long now) {
        for (Invite inv : invites.values()) {
            if (!inv.stream.started() && now - inv.answeredAt > ACK_WAIT_MILLIS) {
                note("点播 " + inv.channelId + " 等不到 ACK，直接开始推流", true);
                startStream(inv);
            }
        }
    }

    private void startStream(Invite inv) {
        if (inv.stream.started()) {
            return;
        }
        if (cfg.has(GbFault.NO_STREAM)) {
            inv.stream.suppress();
            return;
        }
        inv.stream.start();
    }

    private void onBye(SipRequest req, InetSocketAddress from) {
        Invite inv = invites.remove(req.callId());
        if (inv != null) {
            respond(req, from, SipResponse.OK, null);
            inv.stream.stop();
            ptzLabels.remove(inv.channelId);
            note("平台挂断点播 " + inv.channelId + "（已推 " + inv.stream.view().get("packets") + " 个 RTP 包）", false);
            return;
        }
        if (subscriptions.remove(req.callId()) != null) {
            respond(req, from, SipResponse.OK, null);
            note("平台结束了移动位置订阅", false);
            return;
        }
        respond(req, from, SipResponse.CALL_DOES_NOT_EXIST, null);
    }

    private void sendBye(Invite inv) {
        SipRequest r = new SipRequest(SipRequest.BYE, inv.target);
        r.addHeader(SipHeaders.VIA, via());
        r.addHeader(SipHeaders.FROM, inv.deviceAddr);
        r.addHeader(SipHeaders.TO, inv.platformAddr);
        r.addHeader(SipHeaders.CALL_ID, inv.callId);
        r.addHeader(SipHeaders.CSEQ, (++inv.cseq) + " BYE");
        r.addHeader(SipHeaders.MAX_FORWARDS, 70);
        r.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        r.body(null, null);
        sendRequest(r, Kind.OTHER);
    }

    // ================================================================ 收到的应答

    private void onResponse(SipResponse r) {
        CSeq cs = r.cseq();
        String key = r.callId() + "|" + (cs == null ? "" : cs.seq() + " " + cs.method());
        Pending p = r.isProvisional() ? pending.get(key) : pending.remove(key);
        if (p == null) {
            return;
        }
        switch (p.kind()) {
            case REGISTER -> onRegisterResponse(r, false);
            case UNREGISTER -> onRegisterResponse(r, true);
            case KEEPALIVE -> onKeepaliveResponse(r);
            default -> {
                if (!r.isProvisional() && !r.isSuccess()) {
                    note((cs == null ? "" : cs.method()) + " 被平台回 " + r.status() + " " + r.reason(), true);
                }
            }
        }
    }

    private boolean hasPending(Kind k) {
        for (Pending p : pending.values()) {
            if (p.kind() == k) {
                return true;
            }
        }
        return false;
    }

    private void expirePending(long now) {
        List<Kind> expired = new ArrayList<>();
        pending.values().removeIf(p -> {
            if (now >= p.deadline()) {
                expired.add(p.kind());
                return true;
            }
            return false;
        });
        for (Kind k : expired) {
            switch (k) {
                case REGISTER -> registerFailed("注册超时，平台没有应答", now);
                case KEEPALIVE -> keepaliveFailed("心跳超时");
                default -> {
                }
            }
        }
    }

    // ================================================================ 界面上的操作（放进设备线程执行）

    /** 设备侧挂断一个点播 */
    public void hangup(String callId) {
        inbox.offer((Runnable) () -> {
            Invite inv = invites.remove(callId);
            if (inv != null) {
                sendBye(inv);
                inv.stream.stop();
                note("设备挂断点播 " + inv.channelId, false);
            }
        });
    }

    /**
     * 原样发一段 SIP 报文（报文工作台用），返回是否已交给网络
     */
    public boolean sendRaw(byte[] sip) {
        Channel ch = channel;
        if (ch == null || !ch.isActive()) {
            return false;
        }
        SipMessage m;
        try {
            m = SipCodec.parse(sip);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("不是合法的 SIP 报文：" + e.getMessage());
        }
        inbox.offer((Runnable) () -> {
            if (m instanceof SipRequest r) {
                sendRequest(r, Kind.OTHER);
            } else {
                write(m.encode(), server);
            }
        });
        return true;
    }

    /** 报文工作台里的变量 */
    public Map<String, String> variables() {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("deviceId", cfg.deviceId());
        v.put("channelId", cfg.channels().get(0).id());
        v.put("platformId", cfg.platformId());
        v.put("domain", cfg.domain());
        v.put("localIp", localIp);
        v.put("localPort", String.valueOf(localPort));
        v.put("transport", cfg.transportName());
        v.put("sn", String.valueOf(sn.get()));
        MotionSnapshot s = motion.snapshot();
        v.put("lat", String.format(Locale.ROOT, "%.6f", s.position().lat()));
        v.put("lng", String.format(Locale.ROOT, "%.6f", s.position().lng()));
        v.put("speed", String.format(Locale.ROOT, "%.1f", s.speedKmh()));
        v.put("direction", String.valueOf(s.heading()));
        v.put("time", LocalDateTime.now().format(GB_TIME));
        return v;
    }

    // ================================================================ 状态

    public MotionSnapshot motionSnapshot() {
        return motion.snapshot();
    }

    /** 设备详情：注册、对话、推流、日志 */
    public Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("register", regState);
        m.put("registeredAt", registeredAt);
        m.put("expiresAt", registered ? expiresAt : 0);
        m.put("lastKeepaliveOk", lastKeepaliveOk);
        m.put("platformTime", platformTime);
        m.put("local", localIp + ":" + localPort);
        m.put("transport", cfg.transportName());
        m.put("version", cfg.version());
        List<Map<String, Object>> subs = new ArrayList<>();
        for (Subscription s : subscriptions.values()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("callId", s.callId);
            x.put("type", "MobilePosition");
            x.put("interval", s.interval);
            x.put("expiresAt", s.expiresAt);
            x.put("sent", s.sent);
            subs.add(x);
        }
        m.put("subscriptions", subs);
        List<Map<String, Object>> streams = new ArrayList<>();
        for (Invite i : invites.values()) {
            streams.add(i.stream.view());
        }
        m.put("streams", streams);
        synchronized (notes) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (Note n : notes) {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("time", n.time());
                x.put("text", n.text());
                x.put("error", n.error());
                list.add(x);
            }
            m.put("notes", list);
            m.put("sip", new ArrayList<>(recentSip));
        }
        return m;
    }

    private void note(String text, boolean error) {
        synchronized (notes) {
            notes.addLast(new Note(System.currentTimeMillis(), text, error));
            while (notes.size() > MAX_NOTES) {
                notes.removeFirst();
            }
        }
        if (error) {
            log.info("国标设备 {}：{}", cfg.deviceId(), text);
        }
    }

    private void status(EngineListener.Status s, String detail) {
        try {
            listener.status(cfg.deviceId(), s, detail);
        } catch (RuntimeException ignored) {
            // 监听方出错不影响设备
        }
    }

    // ================================================================ 收发

    private SipRequest message(XmlNode body) {
        SipRequest r = new SipRequest(SipRequest.MESSAGE, "sip:" + cfg.platformId() + "@" + cfg.domain());
        r.addHeader(SipHeaders.VIA, via());
        r.addHeader(SipHeaders.FROM, "<sip:" + cfg.deviceId() + "@" + cfg.domain() + ">;tag=" + SipIds.tag());
        r.addHeader(SipHeaders.TO, "<sip:" + cfg.platformId() + "@" + cfg.domain() + ">");
        r.addHeader(SipHeaders.CALL_ID, SipIds.callId(localIp));
        r.addHeader(SipHeaders.CSEQ, "20 MESSAGE");
        r.addHeader(SipHeaders.MAX_FORWARDS, 70);
        r.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        r.body(ManscdpXml.CONTENT_TYPE, encodeXml(body));
        return r;
    }

    private byte[] encodeXml(XmlNode body) {
        return switch (cfg.charset()) {
            case "UTF-8" -> ManscdpXml.encode(body, "UTF-8");
            case "GB2312-UTF8" -> {
                // 声明 GB2312，实际按 UTF-8 编：不少设备这么干，测平台能不能兼容
                String xml = new String(ManscdpXml.encode(body, "UTF-8"), StandardCharsets.UTF_8)
                        .replaceFirst("encoding=\"UTF-8\"", "encoding=\"GB2312\"");
                yield xml.getBytes(StandardCharsets.UTF_8);
            }
            default -> ManscdpXml.encode(body, "GB2312");
        };
    }

    private String via() {
        return Via.format(cfg.transportName(), localIp, localPort, SipIds.branch());
    }

    private String contact(String user) {
        return "<sip:" + user + "@" + localIp + ":" + localPort + ">";
    }

    private void sendRequest(SipRequest r, Kind kind) {
        CSeq cs = r.cseq();
        if (cs != null && !SipRequest.ACK.equals(r.method())) {
            pending.put(r.callId() + "|" + cs.seq() + " " + cs.method(),
                    new Pending(kind, System.currentTimeMillis() + REQUEST_TIMEOUT.toMillis()));
        }
        write(r.encode(), server);
    }

    private void respond(SipRequest req, InetSocketAddress to, int status, String toTag) {
        SipResponse r = req.createResponse(status, null, toTag == null && status >= 200 && SipRequest.INVITE.equals(req.method())
                ? SipIds.tag() : toTag);
        r.addHeader(SipHeaders.USER_AGENT, USER_AGENT);
        r.body(null, null);
        sendResponse(r, to);
    }

    private void sendResponse(SipResponse r, InetSocketAddress to) {
        write(r.encode(), to == null ? server : to);
    }

    private void write(byte[] data, InetSocketAddress to) {
        Channel ch = channel;
        if (ch == null || !ch.isActive()) {
            return;
        }
        trace(true, data);
        if (cfg.tcp()) {
            ch.writeAndFlush(Unpooled.wrappedBuffer(data));
        } else {
            ch.writeAndFlush(new DatagramPacket(Unpooled.wrappedBuffer(data), to));
        }
    }

    private void trace(boolean up, byte[] wire) {
        try {
            listener.frame(cfg.deviceId(), up ? EngineListener.Direction.UP : EngineListener.Direction.DOWN, wire);
        } catch (RuntimeException ignored) {
            // 监听方出错不影响设备
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("time", System.currentTimeMillis());
        m.put("dir", up ? "up" : "down");
        m.put("text", new String(wire, sipCharset(wire)));
        synchronized (notes) {
            recentSip.addLast(m);
            while (recentSip.size() > MAX_SIP) {
                recentSip.removeFirst();
            }
        }
    }

    private static Charset sipCharset(byte[] wire) {
        String head = new String(wire, 0, Math.min(wire.length, 4096), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        return head.contains("encoding=\"gb") ? ManscdpXml.GB18030 : StandardCharsets.UTF_8;
    }

    private CompletableFuture<Channel> open() {
        CompletableFuture<Channel> f = new CompletableFuture<>();
        ChannelFuture cf;
        if (cfg.tcp()) {
            cf = bootstrap.clone().handler(new ChannelInitializer<>() {
                @Override
                protected void initChannel(Channel c) {
                    c.pipeline().addLast(new SipFrameDecoder()).addLast(new SimpleChannelInboundHandler<SipMessage>() {
                        @Override
                        protected void channelRead0(ChannelHandlerContext ctx, SipMessage msg) {
                            trace(false, msg.wire() != null ? msg.wire() : msg.encode());
                            inbox.offer(new Inbound(msg, server));
                        }

                        @Override
                        public void channelInactive(ChannelHandlerContext ctx) {
                            inbox.offer(Closed.INSTANCE);
                        }

                        @Override
                        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                            note("信令连接出错：" + cause.getMessage(), true);
                            ctx.close();
                        }
                    });
                }
            }).connect(server);
        } else {
            cf = new Bootstrap().group(bootstrap.config().group()).channel(NioDatagramChannel.class)
                    .handler(new SimpleChannelInboundHandler<DatagramPacket>() {
                        @Override
                        protected void channelRead0(ChannelHandlerContext ctx, DatagramPacket p) {
                            ByteBuf b = p.content();
                            byte[] data = ByteBufUtil.getBytes(b);
                            if (data.length < 4 || allWhitespace(data)) {
                                return;
                            }
                            trace(false, data);
                            try {
                                inbox.offer(new Inbound(SipCodec.parse(data), p.sender()));
                            } catch (RuntimeException e) {
                                note("收到不合法的 SIP 报文：" + e.getMessage(), true);
                            }
                        }
                    }).bind(new InetSocketAddress(0));
        }
        cf.addListener((ChannelFuture x) -> {
            if (x.isSuccess()) {
                f.complete(x.channel());
            } else {
                f.completeExceptionally(x.cause());
            }
        });
        return f;
    }

    private static boolean allWhitespace(byte[] data) {
        for (byte b : data) {
            if (b != '\r' && b != '\n' && b != ' ') {
                return false;
            }
        }
        return true;
    }

    /** 到平台的出口地址：用一个不发数据的 UDP 套接字 connect 一下，看系统选了哪块网卡 */
    private static String outboundIp(InetSocketAddress server) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.connect(server);
            InetAddress a = s.getLocalAddress();
            if (a != null && !a.isAnyLocalAddress()) {
                return a.getHostAddress();
            }
        } catch (IOException ignored) {
            // 取不到就用回环
        }
        return server.getAddress() != null && server.getAddress().isLoopbackAddress() ? "127.0.0.1" : "127.0.0.1";
    }

    /** Subject: 通道编码:SSRC,平台编码:0 */
    private static String subjectSsrc(String subject) {
        if (subject == null) {
            return "";
        }
        String first = subject.split(",")[0];
        int i = first.indexOf(':');
        return i < 0 ? "" : first.substring(i + 1).trim();
    }

    private VideoSource videoSource(String channelId) {
        String file = cfg.videoFile();
        if (file != null && !file.isBlank()) {
            try {
                return new VideoSource.Ffmpeg(ffmpeg, file);
            } catch (IOException e) {
                note("启动 ffmpeg 失败（" + e.getMessage() + "），改用内置测试画面", true);
            }
        }
        return new VideoSource.Builtin(channelId, motion::speedKmh, () -> ptzLabels.get(channelId));
    }

    private void sleepDriving(Duration d) throws InterruptedException {
        long until = System.currentTimeMillis() + d.toMillis();
        long left;
        while (!stopped && (left = until - System.currentTimeMillis()) > 0) {
            Object o = inbox.poll(Math.min(left, 1000), TimeUnit.MILLISECONDS);
            if (o == Closed.INSTANCE) {
                return;
            }
            tickMotion(System.currentTimeMillis());
        }
    }

    private void tickMotion(long now) {
        double dt = (now - lastMotionAt) / 1000.0;
        if (dt > 0) {
            motion.advance(dt);
            lastMotionAt = now;
        }
        if (now - lastSavedAt >= 10_000) {
            states.put(cfg.deviceId(), motion.state());
            lastSavedAt = now;
        }
    }
}
