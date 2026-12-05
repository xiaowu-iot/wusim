package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.github.xiaowuiot.protocol.gb32960.GbFrameDecoder;
import io.github.xiaowuiot.wusim.engine.config.ServerAddress;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 一辆 32960 车连一个最小的平台（协议库切包 + 应答登入）：登入、实时数据、心跳、登出都按顺序到达
 */
class EvVehicleTest {

    @TempDir
    Path dir;

    @Test
    @Timeout(30)
    void loginRealtimeHeartbeatLogout() throws Exception {
        EventLoopGroup group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        List<GbFrame> received = new CopyOnWriteArrayList<>();
        try {
            Channel server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                    .childHandler(new ChannelInitializer<>() {
                        @Override
                        protected void initChannel(Channel ch) {
                            ch.pipeline().addLast(new GbFrameDecoder(), new EvVehicle.GbFrameEncoder(),
                                    new SimpleChannelInboundHandler<GbFrame>() {
                                        @Override
                                        protected void channelRead0(ChannelHandlerContext ctx, GbFrame f) {
                                            received.add(f);
                                            if (f.command == Gb32960.LOGIN) {
                                                ctx.writeAndFlush(f.reply(GbFrame.OK));
                                            }
                                        }
                                    });
                        }
                    }).bind("127.0.0.1", 0).sync().channel();
            int port = ((InetSocketAddress) server.localAddress()).getPort();
            SimulatorStats stats = new SimulatorStats();
            EvVehicle ev = new EvVehicle(1, new ServerAddress("127.0.0.1", port), Duration.ofMillis(300), Duration.ofMillis(700),
                    RouteBook.load().routeFor(1), new Bootstrap().group(group).channel(NioSocketChannel.class), stats,
                    new VehicleStateStore(dir));
            ev.start(Duration.ZERO);
            long until = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < until
                    && received.stream().filter(f -> f.command == Gb32960.HEARTBEAT).count() < 2) {
                Thread.sleep(100);
            }
            assertThat(stats.gbOnline.get()).isEqualTo(1);
            ev.stop();
            ev.join(Duration.ofSeconds(3));
            Thread.sleep(300);
            server.close().sync();

            assertThat(received.getFirst().command).isEqualTo(Gb32960.LOGIN);
            assertThat(received).allSatisfy(f -> assertThat(f.vin).isEqualTo(ev.vin()));
            assertThat(received.stream().filter(f -> f.command == Gb32960.REALTIME)).hasSizeGreaterThanOrEqualTo(3)
                    .allSatisfy(f -> assertThat(Gb32960.Realtime.decode(f.data).located).isTrue());
            assertThat(received.getLast().command).isEqualTo(Gb32960.LOGOUT);
        } finally {
            group.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }
}
