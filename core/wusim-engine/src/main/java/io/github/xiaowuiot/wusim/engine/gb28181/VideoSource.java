package io.github.xiaowuiot.wusim.engine.gb28181;

import io.github.xiaowuiot.wusim.engine.media.FrameRenderer;
import io.github.xiaowuiot.wusim.engine.media.H264Encoder;
import io.github.xiaowuiot.wusim.engine.support.BeijingTime;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/**
 * 推流的画面来源：一帧一帧给 H.264（Annex B）。
 */
public interface VideoSource extends AutoCloseable {

    /**
     * @param annexB 一帧（关键帧前面带 SPS、PPS）
     * @param key    是否关键帧
     */
    record Frame(byte[] annexB, boolean key) {
    }

    /**
     * 下一帧，按帧率阻塞到该出这一帧的时候
     *
     * @return null 表示没有了
     */
    Frame next() throws IOException, InterruptedException;

    @Override
    void close();

    /**
     * 内置测试画面：路面和车道线 + 时间、通道编码、车速，右上角红色角标显示最近的云台指令。纯 Java 编码，不用 ffmpeg
     */
    final class Builtin implements VideoSource {

        private static final int WIDTH = 480;
        private static final int HEIGHT = 270;
        private static final int FPS = 10;
        private static final long GOP_FRAMES = FPS * 2L;

        private final FrameRenderer renderer;
        private final H264Encoder encoder = new H264Encoder(WIDTH, HEIGHT);
        private final DoubleSupplier speed;
        private final Supplier<String> label;
        private final long startedAt = System.nanoTime();
        private long n;

        /**
         * @param title 画在右上角（通道编码）
         * @param speed 车速
         * @param label 红色角标（云台指令），null 不画
         */
        public Builtin(String title, DoubleSupplier speed, Supplier<String> label) {
            this.renderer = new FrameRenderer(WIDTH, HEIGHT, 1, title);
            this.speed = speed;
            this.label = label;
        }

        @Override
        public Frame next() throws InterruptedException {
            long due = startedAt + n * 1_000_000_000L / FPS;
            long wait = due - System.nanoTime();
            if (wait > 0) {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            }
            renderer.render(n, BeijingTime.now(), speed.getAsDouble(), label.get());
            boolean key = n % GOP_FRAMES == 0;
            n++;
            return new Frame(encoder.encode(renderer.y(), renderer.u(), renderer.v(), key), key);
        }

        @Override
        public void close() {
            // 没有要释放的
        }
    }

    /**
     * 本地视频文件：ffmpeg 按实际速度循环读，转成 H.264 Annex B 从管道输出，每帧前带 AUD，按 AUD 切帧
     */
    final class Ffmpeg implements VideoSource {

        private final Process process;
        private final InputStream in;
        private final byte[] buf = new byte[64 * 1024];
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream(256 * 1024);
        private int len;
        private int pos;
        private boolean eof;
        /** 最近读到的 4 个字节，找起始码用；初值不是 0，开头不会误判 */
        private int window = -1;

        public Ffmpeg(String ffmpeg, String file) throws IOException {
            List<String> cmd = new ArrayList<>(List.of(ffmpeg == null || ffmpeg.isBlank() ? "ffmpeg" : ffmpeg,
                    "-hide_banner", "-loglevel", "error", "-re", "-stream_loop", "-1", "-i", file, "-an",
                    "-c:v", "libx264", "-profile:v", "baseline", "-tune", "zerolatency", "-preset", "veryfast",
                    "-g", "50", "-bsf:v", "h264_metadata=aud=insert", "-f", "h264", "-"));
            this.process = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            this.in = process.getInputStream();
        }

        @Override
        public Frame next() throws IOException {
            // 读到下一个 AUD（00 00 01 09 或 00 00 00 01 09）为止，前面就是一帧
            while (true) {
                if (pos >= len) {
                    if (eof) {
                        return flush();
                    }
                    len = in.read(buf);
                    pos = 0;
                    if (len < 0) {
                        eof = true;
                        len = 0;
                        continue;
                    }
                }
                byte b = buf[pos++];
                pending.write(b);
                // window 是这个字节前面的 4 个字节
                int prev = window;
                window = window << 8 | b & 0xFF;
                if ((b & 0x1F) == 9 && (prev & 0xFFFFFF) == 0x000001) {
                    int n = pending.size();
                    int start = n - 4 - ((prev >>> 24) == 0 ? 1 : 0);
                    if (start > 0) {
                        byte[] p = pending.toByteArray();
                        pending.reset();
                        pending.write(p, start, n - start);
                        return frame(java.util.Arrays.copyOf(p, start));
                    }
                }
            }
        }

        private Frame flush() {
            if (pending.size() == 0) {
                return null;
            }
            byte[] p = pending.toByteArray();
            pending.reset();
            return frame(p);
        }

        private static Frame frame(byte[] au) {
            boolean key = false;
            for (int i = 0; i + 3 < au.length; i++) {
                if (au[i] == 0 && au[i + 1] == 0 && au[i + 2] == 1 && (au[i + 3] & 0x1F) == 5) {
                    key = true;
                    break;
                }
            }
            return new Frame(au, key);
        }

        @Override
        public void close() {
            process.destroyForcibly();
        }
    }
}
