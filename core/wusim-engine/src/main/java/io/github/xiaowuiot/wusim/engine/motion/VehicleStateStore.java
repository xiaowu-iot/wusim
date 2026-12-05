package io.github.xiaowuiot.wusim.engine.motion;

import io.github.xiaowuiot.wusim.engine.support.PersistentMap;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * 车辆状态存档（数据目录下的 vehicle-state.properties）：每台车的位置、方向、里程、油量 / SOC。
 * 车在自己的线程里隔一会儿更新一次，后台每 30 秒落一次盘，退出时再落一次。
 */
public final class VehicleStateStore implements AutoCloseable {

    private static final String FILE_NAME = "vehicle-state.properties";

    private final PersistentMap states;

    public VehicleStateStore(Path dataDir) {
        this.states = new PersistentMap(dataDir.resolve(FILE_NAME),
                "模拟车辆的状态：终端号或 VIN=路线|位置(米)|方向|总里程(米)|油量(升)或SOC(%)。删掉文件，所有车从随机位置、随机里程重新开始",
                "车辆状态", Duration.ofSeconds(30));
    }

    /**
     * @param key 808 终端号，或 32960 的 VIN
     */
    public Optional<VehicleState> get(String key) {
        return VehicleState.decode(states.get(key));
    }

    public void put(String key, VehicleState state) {
        states.put(key, state.encode());
    }

    public Path file() {
        return states.file();
    }

    @Override
    public void close() {
        states.close();
    }
}
