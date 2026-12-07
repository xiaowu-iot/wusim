package io.github.xiaowuiot.wusim.engine.media;

import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;
import io.github.xiaowuiot.wusim.engine.stats.SimulatorStats;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;
import io.netty.bootstrap.Bootstrap;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleSupplier;

/**
 * 一台终端上正在推的流：实时（含对讲、监听、广播）和回放各按通道一路。处理 0x9101 / 0x9102 / 0x9201 / 0x9202。
 * <p>
 * 推流结束（平台断开、回放放完）时推流器自己从这里移除，所以用并发 Map。
 */
@Slf4j
public final class MediaSessions {

    private final Bootstrap bootstrap;
    private final SimulatorStats stats;
    private final String sim;
    private final String tag;
    private final String plate;
    private final DoubleSupplier speed;
    private final Map<Integer, MediaPusher> live = new ConcurrentHashMap<>();
    private final Map<Integer, MediaPusher> playback = new ConcurrentHashMap<>();

    public MediaSessions(Bootstrap bootstrap, SimulatorStats stats, String sim, String tag, String plate, DoubleSupplier speed) {
        this.bootstrap = bootstrap;
        this.stats = stats;
        this.sim = sim;
        this.tag = tag;
        this.plate = plate;
        this.speed = speed;
    }

    /**
     * 0x9101：连到平台给的媒体服务器推流。同一通道已经在推同样的流就不重复推
     *
     * @return 数据类型不支持时返回 false
     */
    public boolean startLive(Jt1078Bodies.RealtimeRequest r) {
        StreamMode mode = StreamMode.ofDataType(r.dataType);
        if (mode == null) {
            return false;
        }
        MediaPusher old = live.get(r.channel);
        if (old != null && !old.isStopped()) {
            if (old.mode() == mode && old.spec().host().equals(r.host) && old.spec().port() == r.tcpPort) {
                log.info("{} 通道 {} 已经在推{}", tag, r.channel, mode.label());
                return true;
            }
            old.stop();
        }
        start(live, new MediaPusher.Spec(sim, tag, plate, r.channel, r.host, r.tcpPort, mode, null, null), speed);
        return true;
    }

    /**
     * 0x9102：关闭（可以只关音频或只关视频）、切换码流、暂停、恢复、关闭对讲
     */
    public void controlLive(Jt1078Bodies.RealtimeControl c) {
        MediaPusher p = live.get(c.channel);
        switch (c.command) {
            case Jt1078Bodies.RealtimeControl.CLOSE -> {
                if (p != null) {
                    // 关闭类型：0 音视频都关，1 只关音频，2 只关视频
                    switch (c.closeType) {
                        case 1 -> p.close(true, false);
                        case 2 -> p.close(false, true);
                        default -> p.stop();
                    }
                }
            }
            case Jt1078Bodies.RealtimeControl.SWITCH_STREAM -> {
                if (p != null) {
                    p.switchStream(c.streamType);
                }
            }
            case Jt1078Bodies.RealtimeControl.PAUSE -> {
                if (p != null) {
                    p.pause();
                }
            }
            case Jt1078Bodies.RealtimeControl.RESUME -> {
                if (p != null) {
                    p.resume();
                }
            }
            // 关闭对讲：这个通道上的，以及所有对讲、广播
            case Jt1078Bodies.RealtimeControl.CLOSE_TALK -> List.copyOf(live.values()).stream()
                    .filter(x -> x == p || x.mode().downlinkAudio())
                    .forEach(MediaPusher::stop);
            default -> log.info("{} 0x9102 控制指令 {} 不认识，忽略", tag, c.command);
        }
    }

    /**
     * 0x9201：录像回放，画面时间从录像的开始时间往后走
     */
    public void startPlayback(Jt1078Bodies.PlaybackRequest r) {
        MediaPusher old = playback.remove(r.channel);
        if (old != null) {
            old.stop();
        }
        LocalDateTime start = r.start != null ? r.start : BeijingTime.now().minusMinutes(30);
        // 录像里的车速和现在无关：用一条平滑的曲线
        DoubleSupplier recordedSpeed = () -> 40 + 20 * Math.sin(System.currentTimeMillis() / 20000.0);
        start(playback, new MediaPusher.Spec(sim, tag, plate, r.channel, r.host, r.tcpPort, StreamMode.PLAYBACK, start, r.end),
                recordedSpeed);
    }

    /**
     * 0x9202：回放控制
     */
    public void controlPlayback(Jt1078Bodies.PlaybackControl c) {
        MediaPusher p = playback.get(c.channel);
        if (p == null) {
            return;
        }
        switch (c.command) {
            case Jt1078Bodies.PlaybackControl.START -> {
                p.playbackSpeed(1);
                p.resume();
            }
            case Jt1078Bodies.PlaybackControl.PAUSE -> p.pause();
            case Jt1078Bodies.PlaybackControl.STOP -> p.stop();
            // 快进 / 快退倍数是编码（JT/T 1078 表 18）：1 一倍 2 两倍 3 四倍 4 八倍 5 十六倍
            case Jt1078Bodies.PlaybackControl.FAST_FORWARD -> p.playbackSpeed(times(c.speed));
            case 4 -> p.playbackSpeed(-times(c.speed));
            case Jt1078Bodies.PlaybackControl.SEEK -> p.seek(c.position);
            default -> log.info("{} 回放控制 {}（模拟器不支持，忽略）", tag, c.command);
        }
    }

    private static int times(int code) {
        return code >= 1 && code <= 5 ? 1 << (code - 1) : 1;
    }

    private void start(Map<Integer, MediaPusher> map, MediaPusher.Spec spec, DoubleSupplier speedSource) {
        MediaPusher p = new MediaPusher(spec, speedSource, stats, stopped -> map.remove(spec.channel(), stopped));
        map.put(spec.channel(), p);
        p.start(bootstrap);
    }

    /**
     * 808 连接断了：真实终端会停掉所有推流，等平台重新请求
     */
    public void stopAll() {
        List.copyOf(live.values()).forEach(MediaPusher::stop);
        List.copyOf(playback.values()).forEach(MediaPusher::stop);
    }

    public MediaPusher live(int channel) {
        return live.get(channel);
    }

    public MediaPusher playback(int channel) {
        return playback.get(channel);
    }

    public int active() {
        return live.size() + playback.size();
    }
}
