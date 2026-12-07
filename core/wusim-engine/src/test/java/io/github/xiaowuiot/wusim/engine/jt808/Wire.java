package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.body.Jt808Body;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Subpackages;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试用的"线路"：终端一侧和平台一侧各一条装好协议库 808 编解码的 EmbeddedChannel。
 * 平台下发的指令先用协议库编码成字节，再由终端一侧解码；终端发出的字节再用平台一侧解码，
 * 所以断言看到的都是协议库真正解出来的报文，不是模拟器自己的对象。
 */
final class Wire implements AutoCloseable {

    private final EmbeddedChannel terminalSide = new EmbeddedChannel();
    private final EmbeddedChannel platformSide = new EmbeddedChannel();
    private final Jt808Link link;
    private final TerminalProfile profile;
    private final AtomicInteger platformSerial = new AtomicInteger(100);

    Wire(TerminalProfile profile, SimulatorStats stats) {
        this.profile = profile;
        Jt808Codecs.addTo(terminalSide.pipeline());
        Jt808Codecs.addTo(platformSide.pipeline());
        if (profile.version() == Jt808Version.V2011) {
            Jt808Codecs.setVersion(platformSide, Jt808Version.V2011);
        }
        this.link = new Jt808Link(terminalSide, profile, stats);
    }

    Jt808Link link() {
        return link;
    }

    Jt808Header platformHeader(int msgId) {
        return Jt808Header.of(profile.version(), profile.phone(), msgId, platformSerial.getAndIncrement());
    }

    /**
     * 平台下发一条指令，返回终端一侧解出来的消息
     */
    List<Jt808Message> deliver(int msgId, Object body) {
        return deliver(List.of(new Jt808Message(platformHeader(msgId), body)));
    }

    /**
     * 平台分包下发
     */
    List<Jt808Message> deliverLarge(int msgId, Jt808Body body, int packetSize) {
        return deliver(Jt808Subpackages.split(Jt808Header.of(profile.version(), profile.phone(), msgId, 0), body, packetSize,
                platformSerial::getAndIncrement));
    }

    private List<Jt808Message> deliver(List<Jt808Message> messages) {
        for (Jt808Message m : messages) {
            platformSide.writeOutbound(m);
        }
        ByteBuf buf;
        while ((buf = platformSide.readOutbound()) != null) {
            terminalSide.writeInbound(buf);
        }
        List<Jt808Message> list = new ArrayList<>();
        Object o;
        while ((o = terminalSide.readInbound()) != null) {
            list.add((Jt808Message) o);
        }
        return list;
    }

    /**
     * 终端到目前为止发出的全部报文，用平台一侧的协议库解码
     */
    List<Jt808Message> sent() {
        ByteBuf buf;
        while ((buf = terminalSide.readOutbound()) != null) {
            platformSide.writeInbound(buf);
        }
        List<Jt808Message> list = new ArrayList<>();
        Object o;
        while ((o = platformSide.readInbound()) != null) {
            list.add((Jt808Message) o);
        }
        return list;
    }

    @Override
    public void close() {
        terminalSide.finishAndReleaseAll();
        platformSide.finishAndReleaseAll();
    }
}
