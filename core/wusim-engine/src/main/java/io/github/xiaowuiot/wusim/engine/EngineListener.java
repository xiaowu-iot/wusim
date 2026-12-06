package io.github.xiaowuiot.wusim.engine;

/**
 * 引擎往外报的事情：每台终端的状态变化、每一帧收发的报文。桌面版靠它画设备列表和收发日志；命令行模拟器不用。
 * <p>
 * 回调在 Netty IO 线程或终端的虚拟线程里调用，实现里不要做耗时的事（放进队列再慢慢处理）。
 */
public interface EngineListener {

    EngineListener NONE = new EngineListener() {
    };

    enum Direction {
        /** 终端 → 平台 */
        UP,
        /** 平台 → 终端 */
        DOWN
    }

    enum Status {
        CONNECTING,
        REGISTERING,
        AUTHENTICATING,
        ONLINE,
        /** 没连上、握手失败或者连接断开，detail 里是原因；之后会自动重连 */
        OFFLINE,
        /** 终端已停止，不会再重连 */
        STOPPED
    }

    /**
     * 一帧完整的报文（含首尾 7E、转义后的原样字节）
     *
     * @param phone 终端号
     */
    default void frame(String phone, Direction direction, byte[] wire) {
    }

    default void status(String phone, Status status, String detail) {
    }
}
