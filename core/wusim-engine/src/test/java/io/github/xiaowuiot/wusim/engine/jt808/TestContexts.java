package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.wusim.engine.SimulatorContext;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;
import io.github.xiaowuiot.wusim.engine.motion.RouteBook;
import io.github.xiaowuiot.wusim.engine.motion.VehicleStateStore;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;

/**
 * 单元测试用的共享上下文：不连网络（bootstrap 为空），耗时任务同步执行，断言时不用等。
 */
final class TestContexts {

    private TestContexts() {
    }

    static SimulatorContext of(SimulatorOptions options, AuthCodeStore store) {
        return new SimulatorContext(options, new SimulatorStats(), store, new VehicleStateStore(options.dataDir()), null,
                RouteBook.load(), Runnable::run);
    }
}
