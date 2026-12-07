package io.github.xiaowuiot.wusim.engine.media;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * 纯 Java 的 H.264 编码器（Baseline Profile），给模拟器造视频用，不依赖 ffmpeg 和本地库。
 * <p>
 * 只用 H.264 里最简单的两种宏块，不做任何变换和熵编码优化：
 * <ul>
 *   <li><b>I_PCM</b>：宏块像素原样写进码流（16×16 亮度 + 两个 8×8 色度 = 384 字节）</li>
 *   <li><b>P_Skip</b>：和参考帧一样，一个比特都不用写</li>
 * </ul>
 * 关键帧全是 I_PCM；其余帧只把变了的宏块写成 I_PCM，没变的跳过。模拟画面大部分是静止背景，
 * 只有文字和车道线在动，码率可以接受（480×270 约 1~2 Mbps）。
 * <p>
 * 码流完全符合标准，浏览器（MSE）、ffmpeg、VLC 都能直接解码。平台只转封装不解码，
 * 用它测收流、分发、回放链路和用真实终端的硬件编码器是等价的。
 * <p>
 * 有状态（参考帧），一路流一个实例，不是线程安全的。
 */
public final class H264Encoder {

    private static final int NAL_SPS = 7;
    private static final int NAL_PPS = 8;
    private static final int NAL_IDR = 5;
    private static final int NAL_SLICE = 1;
    /** I 片里 I_PCM 的 mb_type；P 片里 I 类宏块的编号要再加 5 */
    private static final int MB_I_PCM = 25;
    private static final int P_SLICE_INTRA_OFFSET = 5;

    private final int width;
    private final int height;
    private final int mbWidth;
    private final int mbHeight;
    private final int codedHeight;
    private byte[] prevY;
    private byte[] prevU;
    private byte[] prevV;
    private int frameNum;
    private int idrId;

    public H264Encoder(int width, int height) {
        if (width % 16 != 0 || height % 2 != 0) {
            throw new IllegalArgumentException("宽度要是 16 的倍数，高度要是偶数");
        }
        this.width = width;
        this.height = height;
        this.mbWidth = width / 16;
        this.mbHeight = (height + 15) / 16;
        this.codedHeight = mbHeight * 16;
    }

    /**
     * 编一帧。
     *
     * @param y   亮度，width × height
     * @param u   色度 Cb，(width/2) × (height/2)
     * @param v   色度 Cr
     * @param key 是否关键帧（IDR）；第一帧总是关键帧
     * @return Annex B 格式（带起始码）；关键帧前面带 SPS、PPS，接收端从任何一个关键帧都能开始解码
     */
    public byte[] encode(byte[] y, byte[] u, byte[] v, boolean key) {
        byte[] cy = pad(y, width, height, codedHeight);
        byte[] cu = pad(u, width / 2, height / 2, codedHeight / 2);
        byte[] cv = pad(v, width / 2, height / 2, codedHeight / 2);
        boolean idr = key || prevY == null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(idr ? width * codedHeight * 3 / 2 + 1024 : 16 * 1024);
        if (idr) {
            nal(out, 3, NAL_SPS, sps());
            nal(out, 3, NAL_PPS, pps());
            nal(out, 3, NAL_IDR, slice(cy, cu, cv, true));
            frameNum = 1;
            idrId = (idrId + 1) & 0xFFFF;
        } else {
            nal(out, 2, NAL_SLICE, slice(cy, cu, cv, false));
            // log2_max_frame_num = 4，frame_num 4 位循环
            frameNum = (frameNum + 1) & 0x0F;
        }
        prevY = cy;
        prevU = cu;
        prevV = cv;
        return out.toByteArray();
    }

    /**
     * 高度不是 16 的倍数时，用最后一行补齐到整宏块，SPS 里再裁掉
     */
    private static byte[] pad(byte[] src, int w, int h, int ch) {
        if (h == ch) {
            return src.clone();
        }
        byte[] dst = new byte[w * ch];
        System.arraycopy(src, 0, dst, 0, w * h);
        for (int row = h; row < ch; row++) {
            System.arraycopy(src, (h - 1) * w, dst, row * w, w);
        }
        return dst;
    }

    private byte[] sps() {
        BitWriter b = new BitWriter(32);
        b.u(8, 66);          // profile_idc：Baseline
        b.u(8, 0xC0);        // constraint_set0_flag、constraint_set1_flag
        b.u(8, 30);          // level_idc 3.0
        b.ue(0);             // seq_parameter_set_id
        b.ue(0);             // log2_max_frame_num_minus4
        b.ue(2);             // pic_order_cnt_type 2：显示顺序就是解码顺序，不需要 B 帧
        b.ue(1);             // max_num_ref_frames
        b.u(1, 0);           // gaps_in_frame_num_value_allowed_flag
        b.ue(mbWidth - 1);   // pic_width_in_mbs_minus1
        b.ue(mbHeight - 1);  // pic_height_in_map_units_minus1
        b.u(1, 1);           // frame_mbs_only_flag
        b.u(1, 1);           // direct_8x8_inference_flag
        int crop = (codedHeight - height) / 2;
        b.u(1, crop > 0 ? 1 : 0);
        if (crop > 0) {
            b.ue(0);
            b.ue(0);
            b.ue(0);
            b.ue(crop);      // frame_crop_bottom_offset，4:2:0 下单位是 2 行
        }
        b.u(1, 0);           // vui_parameters_present_flag
        b.trailing();
        return b.toBytes();
    }

    private static byte[] pps() {
        BitWriter b = new BitWriter(16);
        b.ue(0);             // pic_parameter_set_id
        b.ue(0);             // seq_parameter_set_id
        b.u(1, 0);           // entropy_coding_mode_flag：CAVLC
        b.u(1, 0);           // bottom_field_pic_order_in_frame_present_flag
        b.ue(0);             // num_slice_groups_minus1
        b.ue(0);             // num_ref_idx_l0_default_active_minus1
        b.ue(0);             // num_ref_idx_l1_default_active_minus1
        b.u(1, 0);           // weighted_pred_flag
        b.u(2, 0);           // weighted_bipred_idc
        b.se(0);             // pic_init_qp_minus26
        b.se(0);             // pic_init_qs_minus26
        b.se(0);             // chroma_qp_index_offset
        b.u(1, 1);           // deblocking_filter_control_present_flag
        b.u(1, 0);           // constrained_intra_pred_flag
        b.u(1, 0);           // redundant_pic_cnt_present_flag
        b.trailing();
        return b.toBytes();
    }

    private byte[] slice(byte[] y, byte[] u, byte[] v, boolean idr) {
        BitWriter b = new BitWriter(idr ? width * codedHeight * 3 / 2 + 256 : 8 * 1024);
        b.ue(0);                         // first_mb_in_slice
        b.ue(idr ? 7 : 5);               // slice_type：7 = 全 I，5 = 全 P
        b.ue(0);                         // pic_parameter_set_id
        b.u(4, idr ? 0 : frameNum);      // frame_num
        if (idr) {
            b.ue(idrId);                 // idr_pic_id
            b.u(1, 0);                   // no_output_of_prior_pics_flag
            b.u(1, 0);                   // long_term_reference_flag
        } else {
            b.u(1, 0);                   // num_ref_idx_active_override_flag
            b.u(1, 0);                   // ref_pic_list_modification_flag_l0
            b.u(1, 0);                   // adaptive_ref_pic_marking_mode_flag
        }
        b.se(0);                         // slice_qp_delta
        b.ue(1);                         // disable_deblocking_filter_idc：I_PCM 不需要去块滤波
        int skip = 0;
        int total = mbWidth * mbHeight;
        for (int mb = 0; mb < total; mb++) {
            int mx = mb % mbWidth;
            int my = mb / mbWidth;
            if (!idr && unchanged(y, u, v, mx, my)) {
                skip++;
                continue;
            }
            if (idr) {
                b.ue(MB_I_PCM);
            } else {
                b.ue(skip);              // mb_skip_run
                skip = 0;
                b.ue(P_SLICE_INTRA_OFFSET + MB_I_PCM);
            }
            b.alignZero();               // pcm_alignment_zero_bit
            pcm(b, y, width, mx * 16, my * 16, 16);
            pcm(b, u, width / 2, mx * 8, my * 8, 8);
            pcm(b, v, width / 2, mx * 8, my * 8, 8);
        }
        if (skip > 0) {
            b.ue(skip);
        }
        b.trailing();
        return b.toBytes();
    }

    private boolean unchanged(byte[] y, byte[] u, byte[] v, int mx, int my) {
        return blockEquals(y, prevY, width, mx * 16, my * 16, 16)
                && blockEquals(u, prevU, width / 2, mx * 8, my * 8, 8)
                && blockEquals(v, prevV, width / 2, mx * 8, my * 8, 8);
    }

    private static boolean blockEquals(byte[] a, byte[] b, int stride, int x, int y, int size) {
        for (int row = 0; row < size; row++) {
            int off = (y + row) * stride + x;
            if (!Arrays.equals(a, off, off + size, b, off, off + size)) {
                return false;
            }
        }
        return true;
    }

    private static void pcm(BitWriter b, byte[] plane, int stride, int x, int y, int size) {
        for (int row = 0; row < size; row++) {
            b.bytes(plane, (y + row) * stride + x, size);
        }
    }

    /**
     * 一个 NAL：起始码 + NAL 头 + 加了防竞争字节（00 00 0x → 00 00 03 0x）的载荷
     */
    private static void nal(ByteArrayOutputStream out, int refIdc, int type, byte[] rbsp) {
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(1);
        out.write((refIdc << 5) | type);
        int zeros = 0;
        for (byte x : rbsp) {
            int v = x & 0xFF;
            if (zeros >= 2 && v <= 3) {
                out.write(3);
                zeros = 0;
            }
            out.write(v);
            zeros = v == 0 ? zeros + 1 : 0;
        }
    }

    /**
     * 按位写。H.264 的语法元素大多是指数哥伦布码（ue / se）
     */
    static final class BitWriter {
        private byte[] buf;
        private int pos;
        private int cur;
        private int bits;

        BitWriter(int capacity) {
            buf = new byte[Math.max(16, capacity)];
        }

        void u(int n, int value) {
            for (int i = n - 1; i >= 0; i--) {
                cur = (cur << 1) | ((value >> i) & 1);
                if (++bits == 8) {
                    put(cur);
                    cur = 0;
                    bits = 0;
                }
            }
        }

        void ue(int value) {
            int v = value + 1;
            int len = 32 - Integer.numberOfLeadingZeros(v);
            u(len - 1, 0);
            u(len, v);
        }

        void se(int value) {
            ue(value <= 0 ? -2 * value : 2 * value - 1);
        }

        /**
         * 已经字节对齐时整段拷贝，PCM 宏块占码流的绝大部分，逐位写太慢
         */
        void bytes(byte[] src, int off, int len) {
            if (bits != 0) {
                for (int i = 0; i < len; i++) {
                    u(8, src[off + i] & 0xFF);
                }
                return;
            }
            ensure(len);
            System.arraycopy(src, off, buf, pos, len);
            pos += len;
        }

        void alignZero() {
            while (bits != 0) {
                u(1, 0);
            }
        }

        void trailing() {
            u(1, 1);
            alignZero();
        }

        private void put(int b) {
            ensure(1);
            buf[pos++] = (byte) b;
        }

        private void ensure(int n) {
            if (pos + n > buf.length) {
                buf = Arrays.copyOf(buf, Math.max(buf.length * 2, pos + n));
            }
        }

        byte[] toBytes() {
            return Arrays.copyOf(buf, pos);
        }
    }
}
