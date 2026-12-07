package io.github.xiaowuiot.wusim.engine.gb28181;

import java.io.ByteArrayOutputStream;

/**
 * H.264 封装成 MPEG-2 PS（GB/T 28181 附录 C）：每帧一个 PS 包头；关键帧前面再带系统头和节目流映射（PSM），
 * 接收端从任何一个关键帧都能开始解。帧数据放进 PES（流号 0xE0），一个 PES 放不下就拆成几个，每个都带同一个 PTS。
 * <p>
 * 有状态（没有），可以多路共用；但为了和 {@link RtpPacker} 对称，一路流一个实例。
 */
public final class PsMuxer {

    /** 视频流号 */
    static final int VIDEO_STREAM_ID = 0xE0;
    /** PSM 里的流类型：H.264 */
    static final int STREAM_TYPE_H264 = 0x1B;
    /** 一个 PES 包最多装多少字节帧数据（PES_packet_length 16 位，减掉 PES 头） */
    private static final int MAX_PES_PAYLOAD = 65535 - 8;
    /** program_mux_rate：单位 50 字节/秒，给个够大的值 */
    private static final int MUX_RATE = 0x3FFF;

    /**
     * 封一帧
     *
     * @param annexB 一帧 H.264（Annex B，带起始码；关键帧前面带 SPS、PPS）
     * @param pts    显示时间戳，90 kHz
     * @param key    是否关键帧
     */
    public byte[] mux(byte[] annexB, long pts, boolean key) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(annexB.length + 64 + annexB.length / MAX_PES_PAYLOAD * 14);
        packHeader(out, pts);
        if (key) {
            systemHeader(out);
            psm(out);
        }
        for (int off = 0; off < annexB.length; off += MAX_PES_PAYLOAD) {
            int len = Math.min(MAX_PES_PAYLOAD, annexB.length - off);
            pes(out, annexB, off, len, pts);
        }
        return out.toByteArray();
    }

    private static void packHeader(ByteArrayOutputStream out, long scr) {
        out.write(0);
        out.write(0);
        out.write(1);
        out.write(0xBA);
        Bits b = new Bits();
        b.put(0b01, 2);
        b.put(scr >>> 30 & 0x07, 3);
        b.put(1, 1);
        b.put(scr >>> 15 & 0x7FFF, 15);
        b.put(1, 1);
        b.put(scr & 0x7FFF, 15);
        b.put(1, 1);
        b.put(0, 9);
        b.put(1, 1);
        b.put(MUX_RATE, 22);
        b.put(0b11, 2);
        b.put(0x1F, 5);
        b.put(0, 3);
        out.writeBytes(b.bytes());
    }

    private static void systemHeader(ByteArrayOutputStream out) {
        Bits b = new Bits();
        b.put(1, 1);
        b.put(MUX_RATE, 22);
        b.put(1, 1);
        // audio_bound、fixed_flag、CSPS_flag、system_audio_lock_flag、system_video_lock_flag
        b.put(0, 6);
        b.put(0, 1);
        b.put(0, 1);
        b.put(1, 1);
        b.put(1, 1);
        b.put(1, 1);
        // video_bound、packet_rate_restriction_flag、reserved
        b.put(1, 5);
        b.put(0, 1);
        b.put(0x7F, 7);
        // 视频流：stream_id、'11'、P-STD_buffer_bound_scale=1、P-STD_buffer_size_bound（单位 1024 字节）
        b.put(VIDEO_STREAM_ID, 8);
        b.put(0b11, 2);
        b.put(1, 1);
        b.put(0x400, 13);
        byte[] body = b.bytes();
        out.writeBytes(new byte[]{0, 0, 1, (byte) 0xBB, (byte) (body.length >> 8), (byte) body.length});
        out.writeBytes(body);
    }

    private static void psm(ByteArrayOutputStream out) {
        ByteArrayOutputStream p = new ByteArrayOutputStream(32);
        p.writeBytes(new byte[]{0, 0, 1, (byte) 0xBC});
        // program_stream_map_length：后面 6 字节固定部分 + 4 字节流信息 + 4 字节 CRC
        int length = 6 + 4 + 4;
        p.write(length >> 8);
        p.write(length);
        // current_next_indicator=1、reserved、program_stream_map_version=0
        p.write(0xE0);
        // reserved、marker
        p.write(0xFF);
        // program_stream_info_length = 0
        p.write(0);
        p.write(0);
        // elementary_stream_map_length = 4
        p.write(0);
        p.write(4);
        p.write(STREAM_TYPE_H264);
        p.write(VIDEO_STREAM_ID);
        p.write(0);
        p.write(0);
        byte[] head = p.toByteArray();
        int crc = crc32(head, 0, head.length);
        out.writeBytes(head);
        out.write(crc >>> 24);
        out.write(crc >>> 16);
        out.write(crc >>> 8);
        out.write(crc);
    }

    private static void pes(ByteArrayOutputStream out, byte[] data, int off, int len, long pts) {
        int packetLength = 3 + 5 + len;
        out.writeBytes(new byte[]{0, 0, 1, (byte) VIDEO_STREAM_ID, (byte) (packetLength >> 8), (byte) packetLength});
        // '10'、不加扰、数据对齐（帧的第一个 PES）
        out.write(off == 0 ? 0x84 : 0x80);
        // 只带 PTS
        out.write(0x80);
        out.write(5);
        out.write(0x21 | (int) (pts >>> 29 & 0x0E));
        out.write((int) (pts >>> 22));
        out.write((int) (pts >>> 14 & 0xFE) | 1);
        out.write((int) (pts >>> 7));
        out.write((int) (pts << 1 & 0xFE) | 1);
        out.write(data, off, len);
    }

    /** MPEG-2 的 CRC32（多项式 0x04C11DB7，初值全 1，不反转） */
    static int crc32(byte[] data, int off, int len) {
        int crc = 0xFFFFFFFF;
        for (int i = off; i < off + len; i++) {
            crc ^= (data[i] & 0xFF) << 24;
            for (int k = 0; k < 8; k++) {
                crc = (crc & 0x80000000) != 0 ? crc << 1 ^ 0x04C11DB7 : crc << 1;
            }
        }
        return crc;
    }

    /** 按位写，高位在前 */
    private static final class Bits {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        private int cur;
        private int n;

        void put(long value, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                cur = cur << 1 | (int) (value >>> i & 1);
                if (++n == 8) {
                    out.write(cur);
                    cur = 0;
                    n = 0;
                }
            }
        }

        byte[] bytes() {
            if (n != 0) {
                throw new IllegalStateException("没有按字节对齐");
            }
            return out.toByteArray();
        }
    }
}
