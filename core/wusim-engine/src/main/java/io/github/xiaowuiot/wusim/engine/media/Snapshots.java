package io.github.xiaowuiot.wusim.engine.media;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDateTime;

/**
 * 模拟终端拍照：和视频同样的画面（带车牌、通道、北京时间、车速），编码成 JPEG。
 * 拍照指令 0x8801 和主动安全报警附件都用它，平台收到后能直接显示，也能看出是哪台车哪个通道拍的。
 */
public final class Snapshots {

    private static final int WIDTH = 640;
    private static final int HEIGHT = 360;

    private Snapshots() {
    }

    /**
     * @param n     第几张（同一次拍多张时画面略有不同）
     * @param label 右上角角标，比如"抓拍"或报警名称
     */
    public static byte[] jpeg(String plate, int channel, double speed, LocalDateTime time, int n, String label) {
        FrameRenderer renderer = new FrameRenderer(WIDTH, HEIGHT, channel, plate);
        renderer.render(n * 7L, time, speed, label);
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(0.8f);
            writer.write(null, new IIOImage(renderer.image(), null, null), p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
