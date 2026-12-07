package io.github.xiaowuiot.wusim.engine.gb28181;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PsMuxerTest {

    @Test
    void keyFrameHasPackSystemHeaderAndPsm() {
        byte[] frame = {0, 0, 0, 1, 0x67, 1, 2, 0, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 9, 9};
        byte[] ps = new PsMuxer().mux(frame, 90_000, true);
        assertEquals(0xBA, ps[3] & 0xFF);
        assertEquals(0xBB, ps[14 + 3] & 0xFF);
        int sysLen = (ps[18] & 0xFF) << 8 | ps[19] & 0xFF;
        int psm = 20 + sysLen;
        assertEquals(0xBC, ps[psm + 3] & 0xFF);
        int psmLen = (ps[psm + 4] & 0xFF) << 8 | ps[psm + 5] & 0xFF;
        int pes = psm + 6 + psmLen;
        assertEquals(0xE0, ps[pes + 3] & 0xFF);
        // PSM 的 CRC 要对
        int crc = PsMuxer.crc32(ps, psm, 6 + psmLen - 4);
        int stored = (ps[pes - 4] & 0xFF) << 24 | (ps[pes - 3] & 0xFF) << 16 | (ps[pes - 2] & 0xFF) << 8 | ps[pes - 1] & 0xFF;
        assertEquals(crc, stored);
        // PTS = 90000
        long pts = ((long) (ps[pes + 9] & 0x0E) << 29) | ((ps[pes + 10] & 0xFF) << 22) | ((ps[pes + 11] & 0xFE) << 14)
                | ((ps[pes + 12] & 0xFF) << 7) | ((ps[pes + 13] & 0xFF) >> 1);
        assertEquals(90_000, pts);
        assertEquals(frame.length, ps.length - pes - 14);
    }

    @Test
    void bigFrameIsSplitIntoSeveralPes() {
        byte[] frame = new byte[200_000];
        byte[] ps = new PsMuxer().mux(frame, 0, false);
        int count = 0;
        for (int i = 0; i + 3 < ps.length; i++) {
            if (ps[i] == 0 && ps[i + 1] == 0 && ps[i + 2] == 1 && (ps[i + 3] & 0xFF) == 0xE0) {
                count++;
                int len = (ps[i + 4] & 0xFF) << 8 | ps[i + 5] & 0xFF;
                i += 5 + len;
            }
        }
        assertEquals(4, count);
    }

    @Test
    void rtpMarksLastPacketOfFrame() {
        RtpPacker r = new RtpPacker("0100000001", false);
        List<byte[]> list = r.pack(new byte[3000], 1234);
        assertEquals(3, list.size());
        assertEquals(96, list.get(0)[1] & 0xFF);
        assertEquals(0x80 | 96, list.get(2)[1] & 0xFF);
        RtpPacker t = new RtpPacker("1", true);
        byte[] p = t.pack(new byte[10], 0).get(0);
        assertEquals(22, (p[0] & 0xFF) << 8 | p[1] & 0xFF);
    }

    /** 设了系统属性 ps.dump 时，把内置画面封 3 秒 PS 写到文件，用 ffprobe 手工检查 */
    @Test
    void dumpForFfprobe() throws Exception {
        String out = System.getProperty("ps.dump");
        if (out == null) {
            return;
        }
        VideoSource src = new VideoSource.Builtin("34020000001310000001", () -> 36, () -> "PTZ LEFT");
        PsMuxer mux = new PsMuxer();
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        for (int i = 0; i < 30; i++) {
            VideoSource.Frame f = src.next();
            all.writeBytes(mux.mux(f.annexB(), i * 9000L, f.key()));
        }
        Files.write(Path.of(out), all.toByteArray());
        assertTrue(all.size() > 0);
    }
}
