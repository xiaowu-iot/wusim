package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.netty.channel.Channel;

/**
 * Netty 线程交给终端线程的事件。Netty 线程只负责把事件放进终端的收件箱，所有状态都在终端自己的线程里改，
 * 不需要加锁，IO 线程也不会被业务逻辑拖慢。
 */
public sealed interface TerminalEvent {

    /**
     * 收到平台的一条消息
     */
    record Inbound(Channel channel, Jt808Message message) implements TerminalEvent {
    }

    /**
     * 连接断开
     */
    record Closed(Channel channel) implements TerminalEvent {
    }
}
