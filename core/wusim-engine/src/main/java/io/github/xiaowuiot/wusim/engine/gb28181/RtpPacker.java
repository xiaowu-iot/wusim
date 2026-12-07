package io.github.xiaowuiot.wusim.engine.gb28181;

import java.util.ArrayList;
import java.util.List;

/**
 * PS 数据按 RTP 拆包（RFC 3550）：负载类型 96、时间戳 90 kHz、SSRC 用平台在 INVITE 里给的，
 * 一帧拆成多个包时只有最后一个打 marker。TCP 传输时每个包前面加 2 字节长度（RFC 4571）。
 * <p>
 * 有状态（序号），一路流一个实例，不是线程安全的。
 */
public final class RtpPacker {

    public static final int PAYLOAD_TYPE = 96;
    /** 每个 RTP 包最多装多少字节负载，加上 12 字节头和 IP/UDP 头不超过以太网 MTU */
    public static final int MAX_PAYLOAD = 1400;

    private final boolean tcp;
    private volatile int ssrc;
    private int seq;

    /**
     * @param ssrc 平台给的 SSRC（十进制字符串，比如 0100000001）
     * @param tcp  是否 TCP（包前加长度）
     */
    public RtpPacker(String ssrc, boolean tcp) {
        this.ssrc = parseSsrc(ssrc);
        this.tcp = tcp;
        this.seq = (int) (System.nanoTime() & 0x7FFF);
    }

    /** SDP 的 y= 是十进制，最多 10 位，超过 32 位的取低 32 位 */
    public static int parseSsrc(String s) {
        if (s == null || s.isBlank()) {
            return 0;
        }
        try {
            return (int) Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return s.trim().hashCode();
        }
    }

    /** 推流中途换 SSRC（异常场景：用错的 SSRC 推） */
    public void ssrc(int ssrc) {
        this.ssrc = ssrc;
    }

    public int ssrc() {
        return ssrc;
    }

    /**
     * @param ps        一帧的 PS 数据
     * @param timestamp RTP 时间戳（90 kHz）
     * @return 要依次发出的包（TCP 时已带长度前缀）
     */
    public List<byte[]> pack(byte[] ps, long timestamp) {
        List<byte[]> list = new ArrayList<>(ps.length / MAX_PAYLOAD + 1);
        int s = ssrc;
        for (int off = 0; off < ps.length; off += MAX_PAYLOAD) {
            int len = Math.min(MAX_PAYLOAD, ps.length - off);
            boolean last = off + len >= ps.length;
            int head = tcp ? 2 : 0;
            byte[] p = new byte[head + 12 + len];
            if (tcp) {
                int n = 12 + len;
                p[0] = (byte) (n >> 8);
                p[1] = (byte) n;
            }
            p[head] = (byte) 0x80;
            p[head + 1] = (byte) ((last ? 0x80 : 0) | PAYLOAD_TYPE);
            p[head + 2] = (byte) (seq >> 8);
            p[head + 3] = (byte) seq;
            p[head + 4] = (byte) (timestamp >> 24);
            p[head + 5] = (byte) (timestamp >> 16);
            p[head + 6] = (byte) (timestamp >> 8);
            p[head + 7] = (byte) timestamp;
            p[head + 8] = (byte) (s >> 24);
            p[head + 9] = (byte) (s >> 16);
            p[head + 10] = (byte) (s >> 8);
            p[head + 11] = (byte) s;
            System.arraycopy(ps, off, p, head + 12, len);
            seq = (seq + 1) & 0xFFFF;
            list.add(p);
        }
        return list;
    }
}
