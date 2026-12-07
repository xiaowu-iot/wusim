package io.github.xiaowuiot.wusim.core.http;

import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;
import io.github.xiaowuiot.wusim.core.device.DeviceService;
import io.github.xiaowuiot.wusim.core.device.DeviceStore;
import io.github.xiaowuiot.wusim.core.Prefs;
import io.github.xiaowuiot.wusim.core.replies.ReplyRules;
import io.github.xiaowuiot.wusim.core.workbench.Tasks;
import io.github.xiaowuiot.wusim.core.traffic.Traffic;
import io.github.xiaowuiot.wusim.core.traffic.TrafficFile;
import io.github.xiaowuiot.wusim.core.traffic.TrafficStats;
import io.github.xiaowuiot.wusim.core.update.UpdateService;
import io.github.xiaowuiot.wusim.core.workbench.Workbench;
import io.github.xiaowuiot.wusim.engine.Fleet;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.channel.group.ChannelGroup;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.util.concurrent.GlobalEventExecutor;

import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 本地 HTTP + WebSocket 服务：给界面提供接口，前端文件也从这里出。
 * <p>
 * 只监听 127.0.0.1，端口随机；接口和 WebSocket 都要带令牌，Host 头必须是本机，防止别的网页借浏览器来调。
 */
public final class CoreServer {

    private final CoreOptions opt;
    private final ChannelGroup clients = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    private final UpdateService updates;
    private final ApiRoutes api;
    private final Traffic traffic;
    private final DeviceService devices;
    private final Workbench workbench;
    private final Prefs prefs;
    private final ReplyRules replyRules;
    private final Tasks tasks;
    private final TrafficStats trafficStats = new TrafficStats();
    private final TrafficFile trafficFile;
    private volatile boolean everConnected;
    private EventLoopGroup group;
    private int port;

    public CoreServer(CoreOptions opt) {
        this.opt = opt;
        this.updates = new UpdateService(opt, this::broadcast);
        this.traffic = new Traffic(100_000, this::broadcast);
        Fleet fleet = new Fleet(opt.dataDir.resolve("sim"), traffic);
        this.replyRules = new ReplyRules(opt.dataDir);
        fleet.replies(replyRules);
        this.devices = new DeviceService(new DeviceStore(opt.dataDir), fleet, this::broadcast);
        traffic.addSink(devices);
        this.workbench = new Workbench(devices);
        traffic.addSink(trafficStats);
        this.trafficFile = new TrafficFile(opt.dataDir.resolve("logs"));
        traffic.addSink(trafficFile);
        this.prefs = new Prefs(opt.dataDir);
        this.tasks = new Tasks(opt.dataDir, prefs, workbench, this::broadcast);
        prefs.onChange(s -> {
            workbench.zone(s.zone());
            trafficFile.configure(s.logToDisk, s.logRetentionDays);
        });
        devices.ffmpeg(prefs.settings().ffmpegPath);
        prefs.onChange(s -> devices.ffmpeg(s.ffmpegPath));
        this.api = new ApiRoutes(opt, this, updates);
    }

    public int start() throws InterruptedException {
        // 界面只有一两个连接，一个线程足够
        group = new NioEventLoopGroup(1);
        ServerBootstrap b = new ServerBootstrap()
                .group(group)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        ch.pipeline()
                                .addLast(new HttpServerCodec())
                                .addLast(new HttpObjectAggregator(16 * 1024 * 1024))
                                .addLast(new HttpHandler(opt, api, StaticFiles.of(opt.webDir)))
                                .addLast(new WebSocketServerProtocolHandler("/ws", null, false, 1024 * 1024, false, true))
                                .addLast(new WsHandler(CoreServer.this));
                    }
                });
        Channel ch = b.bind(opt.host, opt.port).sync().channel();
        port = ((InetSocketAddress) ch.localAddress()).getPort();
        group.scheduleAtFixedRate(this::pushStats, 1, 1, TimeUnit.SECONDS);
        return port;
    }

    public int port() {
        return port;
    }

    public Traffic traffic() {
        return traffic;
    }

    public DeviceService devices() {
        return devices;
    }

    public ReplyRules replyRules() {
        return replyRules;
    }

    public Tasks tasks() {
        return tasks;
    }

    public Prefs prefs() {
        return prefs;
    }

    public TrafficStats trafficStats() {
        return trafficStats;
    }

    public Workbench workbench() {
        return workbench;
    }

    /** 退出前：停掉所有模拟终端（鉴权码、车辆状态落盘） */
    public void stopSimulation() {
        tasks.close();
        traffic.close();
        trafficFile.close();
        devices.close();
    }

    void clientJoined(Channel ch) {
        clients.add(ch);
        everConnected = true;
    }

    public int clientCount() {
        return clients.size();
    }

    public boolean everConnected() {
        return everConnected;
    }

    /** 给所有界面推一条消息 */
    public void broadcast(Map<String, ?> msg) {
        if (clients.isEmpty()) {
            return;
        }
        try {
            clients.writeAndFlush(new TextWebSocketFrame(Core.JSON.writeValueAsString(msg)));
        } catch (Exception e) {
            Core.log("推送失败：" + e.getMessage());
        }
    }

    private void pushStats() {
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "stats");
        m.put("heapUsedMB", (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024);
        m.put("heapMaxMB", rt.maxMemory() / 1024 / 1024);
        m.put("threads", Thread.activeCount());
        m.put("clients", clients.size());
        m.put("time", System.currentTimeMillis());
        broadcast(m);
    }
}
