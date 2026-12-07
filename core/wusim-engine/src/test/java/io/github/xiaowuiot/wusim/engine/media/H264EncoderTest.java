package io.github.xiaowuiot.wusim.engine.media;

import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;
import io.github.xiaowuiot.protocol.jt1078.media.H264;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class H264EncoderTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 4, 10, 0, 0);

    /**
     * 关键帧：SPS + PPS + IDR；之后的帧只有一个普通片，而且只编码变了的宏块，比关键帧小得多
     */
    @Test
    void keyFrameCarriesParameterSetsAndPFramesAreSmall() {
        FrameRenderer r = new FrameRenderer(480, 270, 1, "粤BA0001");
        H264Encoder e = new H264Encoder(480, 270);

        r.render(0, T0, 40, null);
        byte[] key = e.encode(r.y(), r.u(), r.v(), false);
        List<byte[]> nals = H264.split(key);
        assertThat(nals).extracting(H264::type).containsExactly(H264.NAL_SPS, H264.NAL_PPS, H264.NAL_IDR);

        r.render(1, T0, 40, null);
        byte[] p = e.encode(r.y(), r.u(), r.v(), false);
        assertThat(H264.split(p)).extracting(H264::type).containsExactly(H264.NAL_SLICE);
        assertThat(p.length).isLessThan(key.length / 3);

        // 画面完全不变：全部跳过，只剩片头
        byte[] same = e.encode(r.y(), r.u(), r.v(), false);
        assertThat(same.length).isLessThan(32);

        byte[] forced = e.encode(r.y(), r.u(), r.v(), true);
        assertThat(H264.split(forced)).extracting(H264::type).contains(H264.NAL_IDR);
    }

    /**
     * 防竞争字节：载荷里不能出现 00 00 00 / 00 00 01 / 00 00 02，否则解码器会错误地切 NAL
     */
    @Test
    void payloadHasEmulationPrevention() {
        H264Encoder e = new H264Encoder(16, 16);
        byte[] black = new byte[256];
        byte[] chroma = new byte[64];
        byte[] key = e.encode(black, chroma, chroma, true);
        List<byte[]> nals = H264.split(key);
        assertThat(nals).hasSize(3);
        byte[] idr = nals.get(2);
        for (int i = 0; i + 2 < idr.length; i++) {
            boolean zeroZero = idr[i] == 0 && idr[i + 1] == 0;
            assertThat(zeroZero && (idr[i + 2] & 0xFF) <= 2).as("偏移 %d", i).isFalse();
        }
    }

    @Test
    void snapshotIsAValidJpeg() throws IOException {
        byte[] jpeg = Snapshots.jpeg("粤BA0001", 2, 35, T0, 0, "抓拍");
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertThat(img.getWidth()).isEqualTo(640);
        assertThat(img.getHeight()).isEqualTo(360);
    }

    @Test
    void recordingCatalogListsFinishedSegmentsOnly() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 4, 9, 20);
        var list = RecordingCatalog.query(new Jt1078Bodies.ResourceQuery(0, null, null, 0, 0, 0, 0), now);
        // 7:00 起每 15 分钟一段，录完的是 7:00~9:00 共 9 段，每段 4 个通道；9:15 那段还在录，不列出
        assertThat(list).hasSize(9 * CameraChannel.values().length);
        assertThat(list).allSatisfy(r -> assertThat(r.getEnd()).isBeforeOrEqualTo(now));
    }
}
