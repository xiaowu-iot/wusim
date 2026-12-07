package io.github.xiaowuiot.wusim.engine.gb28181;

import io.github.xiaowuiot.protocol.gb28181.sdp.MediaTransport;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 一路点播的媒体：收到 INVITE 时先占好本地端口（写进应答的 SDP），收到 ACK 后在虚拟线程里取帧 → 封 PS → 拆 RTP → 发给平台。
 * <ul>
 *   <li>UDP：发到 SDP 里 c= / m= 给的地址端口</li>
 *   <li>TCP 被动（平台 setup:passive）：设备去连平台给的地址端口</li>
 *   <li>TCP 主动（平台 setup:active）：设备在本地端口上等平台来连</li>
 * </ul>
 */
@Slf4j
public final class GbStream {

    /** 平台主动连我们时最多等多久 */
    private static final int ACCEPT_TIMEOUT_MILLIS = 15_000;
    /** 「推流中断」异常：推几秒后停 */
    private static final long BREAK_AFTER_MILLIS = 5_000;
    /** 一帧超过这么多包才平滑 */
    private static final int PACE_MIN_PACKETS = 16;
    /** 一帧最多摊在多长时间里发完（帧间隔 100 毫秒） */
    private static final long PACE_NANOS = 40_000_000;

    /**
     * @param callId    INVITE 的 Call-ID
     * @param channelId 通道编码
     * @param target    平台收流地址
     * @param transport 平台 SDP 里的传输方式
     * @param ssrc      平台给的 SSRC（十进制）
     */
    public record Spec(String callId, String channelId, InetSocketAddress target, MediaTransport transport, String ssrc) {
    }

    private final Spec spec;
    private final String localIp;
    private final Supplier<VideoSource> source;
    private final boolean wrongSsrc;
    private final boolean breakAfterSeconds;
    private final Consumer<String> note;
    private final DatagramSocket udp;
    private final ServerSocket listen;
    private final long createdAt = System.currentTimeMillis();
    private volatile Thread worker;
    private volatile boolean stopped;
    private volatile boolean suppressed;
    private volatile Socket tcp;
    private volatile String state = "waiting-ack";
    private volatile long startedAt;
    private volatile long packets;
    private volatile long bytes;
    private volatile long frames;
    private volatile double kbps;

    /**
     * 占好本地端口
     *
     * @param source    开始推流时调用，拿画面来源
     * @param wrongSsrc 用错的 SSRC
     * @param breakIt   推几秒后停
     * @param note      往设备日志里写一行
     */
    public GbStream(Spec spec, String localIp, Supplier<VideoSource> source, boolean wrongSsrc, boolean breakIt,
                    Consumer<String> note) throws IOException {
        this.spec = spec;
        this.localIp = localIp;
        this.source = source;
        this.wrongSsrc = wrongSsrc;
        this.breakAfterSeconds = breakIt;
        this.note = note;
        if (spec.transport() == MediaTransport.UDP) {
            this.udp = new DatagramSocket(0);
            this.udp.setSendBufferSize(1 << 20);
            this.listen = null;
        } else if (spec.transport() == MediaTransport.TCP_ACTIVE) {
            this.udp = null;
            this.listen = new ServerSocket(0);
            this.listen.setSoTimeout(ACCEPT_TIMEOUT_MILLIS);
        } else {
            this.udp = null;
            this.listen = null;
        }
    }

    /** 写进应答 SDP 的本地端口；TCP 被动时是个占位（设备连出去时系统分配） */
    public int localPort() {
        if (udp != null) {
            return udp.getLocalPort();
        }
        if (listen != null) {
            return listen.getLocalPort();
        }
        return 9;
    }

    public Spec spec() {
        return spec;
    }

    /** 收到 ACK：开始推 */
    public synchronized void start() {
        if (worker != null || stopped) {
            return;
        }
        worker = Thread.ofVirtual().name("gb-rtp-" + spec.channelId()).start(this::run);
    }

    public boolean started() {
        return worker != null || suppressed;
    }

    /** 异常开关「点播不推流」：应答了但什么都不发，端口照样占着，等平台超时 BYE */
    public void suppress() {
        suppressed = true;
        state = "no-stream";
    }

    public void stop() {
        stopped = true;
        state = "stopped";
        closeQuietly();
        Thread t = worker;
        if (t != null) {
            t.interrupt();
        }
    }

    public boolean stopped() {
        return stopped;
    }

    private void run() {
        startedAt = System.currentTimeMillis();
        VideoSource src = null;
        try {
            OutputStream out = null;
            if (spec.transport() == MediaTransport.TCP_PASSIVE) {
                state = "connecting";
                Socket s = new Socket();
                s.connect(spec.target(), 5000);
                s.setTcpNoDelay(true);
                tcp = s;
                out = s.getOutputStream();
            } else if (spec.transport() == MediaTransport.TCP_ACTIVE) {
                state = "accepting";
                Socket s = listen.accept();
                s.setTcpNoDelay(true);
                tcp = s;
                out = s.getOutputStream();
            }
            src = source.get();
            state = "streaming";
            RtpPacker rtp = new RtpPacker(spec.ssrc(), spec.transport().tcp());
            if (wrongSsrc) {
                rtp.ssrc(rtp.ssrc() + 1);
            }
            PsMuxer ps = new PsMuxer();
            long windowStart = System.currentTimeMillis();
            long windowBytes = 0;
            while (!stopped) {
                VideoSource.Frame f = src.next();
                if (f == null || stopped) {
                    break;
                }
                long now = System.currentTimeMillis();
                if (breakAfterSeconds && now - startedAt > BREAK_AFTER_MILLIS) {
                    state = "broken";
                    note.accept("推流已按异常开关中断（" + spec.channelId() + "，会话没有挂断）");
                    while (!stopped) {
                        Thread.sleep(1000);
                    }
                    break;
                }
                // 90 kHz 时间戳按真实时间走，文件源和内置画面一样
                long pts = (now - startedAt) * 90;
                byte[] data = ps.mux(f.annexB(), pts, f.key());
                List<byte[]> list = rtp.pack(data, pts);
                long frameStart = System.nanoTime();
                for (int i = 0; i < list.size(); i++) {
                    byte[] p = list.get(i);
                    if (out != null) {
                        out.write(p);
                    } else {
                        udp.send(new DatagramPacket(p, p.length, spec.target()));
                        // UDP 平滑发送：关键帧一百多个包一下子打出去，接收端缓冲小就会丢；摊在 PACE_NANOS 内发完
                        if (list.size() > PACE_MIN_PACKETS) {
                            long due = frameStart + PACE_NANOS * (i + 1) / list.size();
                            long ahead = due - System.nanoTime();
                            if (ahead > 1_000_000) {
                                java.util.concurrent.locks.LockSupport.parkNanos(ahead);
                            }
                        }
                    }
                    bytes += p.length;
                    windowBytes += p.length;
                }
                if (out != null) {
                    out.flush();
                }
                packets += list.size();
                frames++;
                if (now - windowStart >= 1000) {
                    kbps = windowBytes * 8.0 / (now - windowStart);
                    windowStart = now;
                    windowBytes = 0;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            if (!stopped) {
                state = "error";
                note.accept("推流出错（" + spec.channelId() + " → " + spec.target() + "）：" + e.getMessage());
                log.warn("国标推流出错 {} → {}：{}", spec.channelId(), spec.target(), e.toString());
            }
        } finally {
            if (src != null) {
                src.close();
            }
            closeQuietly();
            if (!"error".equals(state) && !"broken".equals(state)) {
                state = "stopped";
            }
        }
    }

    private void closeQuietly() {
        try {
            if (udp != null) {
                udp.close();
            }
            if (listen != null) {
                listen.close();
            }
            Socket s = tcp;
            if (s != null) {
                s.close();
            }
        } catch (IOException ignored) {
            // 关闭失败不用管
        }
    }

    /** 界面上显示的推流状态 */
    public Map<String, Object> view() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("callId", spec.callId());
        m.put("channelId", spec.channelId());
        m.put("target", hostPort(spec.target()));
        m.put("transport", spec.transport().name());
        m.put("ssrc", spec.ssrc());
        m.put("localPort", localPort());
        m.put("state", state);
        m.put("createdAt", createdAt);
        m.put("startedAt", startedAt);
        m.put("packets", packets);
        m.put("bytes", bytes);
        m.put("frames", frames);
        m.put("kbps", Math.round(kbps));
        return m;
    }

    private static String hostPort(InetSocketAddress a) {
        InetAddress ip = a.getAddress();
        return (ip == null ? a.getHostString() : ip.getHostAddress()) + ":" + a.getPort();
    }

    public String localIp() {
        return localIp;
    }
}
