package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.gb32960.EvVehicle;
import io.github.xiaowuiot.wusim.engine.jt808.AuthCodeStore;
import io.github.xiaowuiot.wusim.engine.jt808.Terminal;
import io.github.xiaowuiot.wusim.engine.jt808.TerminalProfile;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.github.xiaowuiot.wusim.engine.stats.StatsReporter;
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

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 模拟器本体：建好共享的 Netty 线程组，按参数造出 808 终端和 32960 车辆，错开时间依次启动，定时打印汇总，停止时优雅退出。
 * <p>
 * 资源：所有连接共用一个 EventLoopGroup（默认 CPU 核数 × 2 个线程），每台车一个虚拟线程。
 * 几千台车压测时，平台线程数仍然只有 IO 线程那几个。
 */
@Slf4j
public final class Simulator implements AutoCloseable {

    private final SimulatorOptions options;
    private final SimulatorStats stats = new SimulatorStats();
    private final EventLoopGroup group;
    private final ExecutorService offload = Executors.newVirtualThreadPerTaskExecutor();
    private final AuthCodeStore authCodes;
    private final VehicleStateStore vehicleStates;
    private final SimulatorContext context;
    private final List<Terminal> terminals = new ArrayList<>();
    private final List<EvVehicle> evs = new ArrayList<>();
    private StatsReporter reporter;

    public Simulator(SimulatorOptions options) {
        this.options = options;
        // 先读路线：自己的路线文件写错了直接报错退出，不用先建线程组
        RouteBook routes = options.routesFile() == null ? RouteBook.load() : RouteBook.load(options.routesFile());
        this.group = new MultiThreadIoEventLoopGroup(options.ioThreads(), new DefaultThreadFactory("sim-io", true),
                NioIoHandler.newFactory());
        Bootstrap bootstrap = new Bootstrap().group(group).channel(NioSocketChannel.class)
                .option(ChannelOption.TCP_NODELAY, true)
                .option(ChannelOption.SO_KEEPALIVE, true)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
                // 推流时发送缓冲区堆积超过 1MB 就算"网络跟不上"，推流器据此丢帧，不会把内存撑爆
                .option(ChannelOption.WRITE_BUFFER_WATER_MARK, new WriteBufferWaterMark(512 * 1024, 1024 * 1024));
        this.authCodes = new AuthCodeStore(options.dataDir());
        this.vehicleStates = new VehicleStateStore(options.dataDir());
        this.context = new SimulatorContext(options, stats, authCodes, vehicleStates, bootstrap, routes, offload);
    }

    /**
     * 造车并按 --ramp 错开启动，不阻塞
     */
    public Simulator start() {
        RouteBook routes = context.routes();
        double perSecond = options.rampPerSecond();
        for (int no = 1; no <= options.count(); no++) {
            TerminalProfile p = new TerminalProfile(no, options.phoneOf(no), TerminalProfile.plateOf(options.plateProvince(), no),
                    options.versionMode().versionOf(no), options.faults().faultsOf(no));
            Terminal t = new Terminal(p, context);
            terminals.add(t);
            t.start(Duration.ofMillis(Math.round((no - 1) * 1000 / perSecond)));
        }
        for (int no = 1; no <= options.gbCount(); no++) {
            // 32960 的车从路线表的另一头开始分配，不和 808 的车挤在同一条路的同一个位置
            EvVehicle ev = new EvVehicle(no, options.gbServer(), options.gbInterval(), options.heartbeatInterval(),
                    routes.routeFor(no + routes.routes().size() / 2), context.bootstrap(), stats, vehicleStates);
            evs.add(ev);
            ev.start(Duration.ofMillis(Math.round((no - 1) * 1000 / perSecond)));
        }
        reporter = new StatsReporter(stats, options.count(), options.gbCount(), options.statsInterval(), System.out).start();
        return this;
    }

    /**
     * 打印启动信息
     */
    public void printBanner(PrintStream out) {
        out.println("Wusim 终端模拟器");
        if (options.count() > 0) {
            out.printf("  808：%d 台车 → %s，协议 %s，终端号 %s ~ %s，位置间隔 %d 秒，心跳 %d 秒%n", options.count(), options.server(),
                    options.versionMode().label(), options.phoneOf(1), options.phoneOf(options.count()),
                    options.reportInterval().toSeconds(), options.heartbeatInterval().toSeconds());
            out.printf("  故障场景：%s%n", options.faults());
            out.printf("  主动安全：%s；1078 音视频：%s%n",
                    options.activeSafety() ? "开（平均每行驶 " + options.safetyInterval().toSeconds() + " 秒一次）" : "关",
                    options.video() ? "开" : "关");
            out.printf("  鉴权码：%s%n", authCodes.file().toAbsolutePath());
        }
        out.printf("  路线：%s，%d 条，共 %.0f 公里；车辆状态存档：%s%n",
                options.routesFile() == null ? "内置深圳路线" : options.routesFile(), context.routes().routes().size(),
                context.routes().totalLength() / 1000, vehicleStates.file().toAbsolutePath());
        if (options.gbCount() > 0) {
            out.printf("  32960：%d 台新能源车 → %s，上报间隔 %d 秒%n", options.gbCount(), options.gbServer(),
                    options.gbInterval().toSeconds());
        }
        out.printf("  IO 线程 %d 个，每台车一个虚拟线程，按 Ctrl+C 停止%n",
                options.ioThreads() > 0 ? options.ioThreads() : Runtime.getRuntime().availableProcessors() * 2);
    }

    public SimulatorStats stats() {
        return stats;
    }

    public List<Terminal> terminals() {
        return Collections.unmodifiableList(terminals);
    }

    public List<EvVehicle> evs() {
        return Collections.unmodifiableList(evs);
    }

    @Override
    public void close() {
        if (reporter != null) {
            reporter.close();
            System.out.println(reporter.line());
        }
        terminals.forEach(Terminal::stop);
        evs.forEach(EvVehicle::stop);
        try {
            for (Terminal t : terminals) {
                t.join(Duration.ofSeconds(2));
            }
            for (EvVehicle ev : evs) {
                ev.join(Duration.ofSeconds(2));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        offload.shutdownNow();
        authCodes.close();
        vehicleStates.close();
        // 给登出报文一点时间发出去
        group.shutdownGracefully(200, 3000, TimeUnit.MILLISECONDS).syncUninterruptibly();
        log.info("模拟器已停止");
    }
}
