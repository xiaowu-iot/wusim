package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.jt808.AuthCodeStore;
import io.github.xiaowuiot.wusim.engine.jt808.ReplyPolicy;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.bootstrap.Bootstrap;

import java.util.concurrent.Executor;

/**
 * 所有车共享的东西：参数、计数、鉴权码和车辆状态存档、Netty 客户端模板、路线。
 *
 * @param bootstrap 已经设置好共享 EventLoopGroup 和 Channel 类型的模板，各连接 clone 后再加自己的 handler
 * @param offload   拍照、附件这类 CPU 活放到哪里跑（默认每个任务一个虚拟线程；测试里可以换成同步执行）
 * @param listener  终端状态和收发报文往外报给谁（命令行模拟器不用，传 {@link EngineListener#NONE}）
 * @param replies   平台指令怎么应答（命令行模拟器用 {@link ReplyPolicy#DEFAULT}）
 */
public record SimulatorContext(SimulatorOptions options, SimulatorStats stats, AuthCodeStore authCodes,
                               VehicleStateStore vehicleStates, Bootstrap bootstrap, RouteBook routes, Executor offload,
                               EngineListener listener, ReplyPolicy replies) {

    public SimulatorContext(SimulatorOptions options, SimulatorStats stats, AuthCodeStore authCodes,
                            VehicleStateStore vehicleStates, Bootstrap bootstrap, RouteBook routes, Executor offload,
                            EngineListener listener) {
        this(options, stats, authCodes, vehicleStates, bootstrap, routes, offload, listener, ReplyPolicy.DEFAULT);
    }

    public SimulatorContext(SimulatorOptions options, SimulatorStats stats, AuthCodeStore authCodes,
                            VehicleStateStore vehicleStates, Bootstrap bootstrap, RouteBook routes, Executor offload) {
        this(options, stats, authCodes, vehicleStates, bootstrap, routes, offload, EngineListener.NONE, ReplyPolicy.DEFAULT);
    }
}
