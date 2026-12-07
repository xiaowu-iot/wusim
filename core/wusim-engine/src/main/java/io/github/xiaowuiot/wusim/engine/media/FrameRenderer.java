package io.github.xiaowuiot.wusim.engine.media;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Random;

/**
 * 画模拟摄像头的画面：一眼能看出是哪台车、哪个通道、什么时间、车速多少。
 * <ul>
 *   <li>前向 / 后向：路面和车道线，车道线随车速流动，停车时不动</li>
 *   <li>驾驶员：驾驶室和司机</li>
 *   <li>车内：座椅</li>
 * </ul>
 * 背景只画一次，每帧只重画会动的部分：P 帧里变化的宏块少，码率低。
 * <p>
 * 有状态（画布），一路流一个实例。
 */
public final class FrameRenderer {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    static {
        // 服务器上没有显示器，AWT 必须无头模式
        System.setProperty("java.awt.headless", "true");
    }

    private final int width;
    private final int height;
    private final int channel;
    private final String plate;
    private final BufferedImage background;
    private final BufferedImage frame;
    private final byte[] y;
    private final byte[] u;
    private final byte[] v;
    private final Font small;
    private final Font big;

    public FrameRenderer(int width, int height, int channel, String plate) {
        this.width = width;
        this.height = height;
        this.channel = channel;
        this.plate = plate;
        this.background = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        this.frame = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        this.y = new byte[width * height];
        this.u = new byte[width * height / 4];
        this.v = new byte[width * height / 4];
        this.small = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(11, height / 16));
        this.big = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(13, height / 11));
        drawBackground(new Random(plate.hashCode() * 31L + channel));
    }

    private void drawBackground(Random r) {
        Graphics2D g = background.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            CameraChannel c = CameraChannel.of(channel);
            switch (c == null ? CameraChannel.CABIN : c) {
                case FRONT -> drawRoad(g, r, true);
                case REAR -> drawRoad(g, r, false);
                case DRIVER -> drawCab(g);
                case CABIN -> drawCabin(g);
            }
        } finally {
            g.dispose();
        }
    }

    private void drawRoad(Graphics2D g, Random r, boolean hood) {
        int horizon = height * 45 / 100;
        g.setPaint(new GradientPaint(0, 0, new Color(120, 170, 225), 0, horizon, new Color(205, 225, 240)));
        g.fillRect(0, 0, width, horizon);
        for (int x = 0; x < width; x += 14 + r.nextInt(18)) {
            int bh = height / 9 + r.nextInt(height / 4);
            int c = 140 + r.nextInt(60);
            g.setColor(new Color(c, c + 5, c + 15));
            g.fillRect(x, horizon - bh, 12 + r.nextInt(12), bh);
        }
        g.setPaint(new GradientPaint(0, horizon, new Color(95, 98, 105), 0, height, new Color(60, 62, 68)));
        g.fillRect(0, horizon, width, height - horizon);
        g.setColor(new Color(230, 230, 220));
        g.setStroke(new BasicStroke(3));
        g.drawLine(0, height, width * 45 / 100, horizon);
        g.drawLine(width, height, width * 55 / 100, horizon);
        if (hood) {
            g.setColor(new Color(25, 28, 34));
            g.fill(new Polygon(new int[]{0, width, width, 0},
                    new int[]{height - height / 12, height - height / 12, height, height}, 4));
        }
    }

    private void drawCab(Graphics2D g) {
        g.setPaint(new GradientPaint(0, 0, new Color(40, 42, 48), 0, height, new Color(20, 21, 25)));
        g.fillRect(0, 0, width, height);
        g.setColor(new Color(70, 75, 85));
        g.fillRect(0, 0, width, height / 3);
        g.setColor(new Color(150, 170, 190));
        g.fillRect(width / 10, height / 20 + height / 12, width * 8 / 10, height / 5);
        g.setColor(new Color(60, 70, 90));
        g.fillRoundRect(width * 35 / 100, height * 55 / 100, width * 3 / 10, height / 2, 30, 30);
        g.setColor(new Color(220, 185, 160));
        g.fillOval(width * 42 / 100, height * 28 / 100, width * 16 / 100, height * 30 / 100);
        g.setColor(new Color(30, 30, 35));
        g.fillArc(width * 42 / 100, height * 26 / 100, width * 16 / 100, height * 16 / 100, 0, 180);
        g.setStroke(new BasicStroke(6));
        g.setColor(new Color(15, 15, 18));
        g.drawOval(width * 30 / 100, height * 70 / 100, width * 40 / 100, height * 50 / 100);
    }

    private void drawCabin(Graphics2D g) {
        g.setColor(new Color(62, 64, 70));
        g.fillRect(0, 0, width, height);
        g.setColor(new Color(48, 50, 55));
        g.fill(new Polygon(new int[]{0, width, width * 3 / 4, width / 4}, new int[]{height, height, height / 2, height / 2}, 4));
        // 两排座椅，近大远小
        for (int row = 0; row < 3; row++) {
            int sh = height / 5 - row * height / 30;
            int sw = width / 7 - row * width / 60;
            int sy = height * 3 / 4 - row * height / 7 - sh;
            for (int side = 0; side < 2; side++) {
                int sx = side == 0 ? width / 2 - sw - width / 12 + row * width / 40 : width / 2 + width / 12 - row * width / 40;
                g.setColor(new Color(40, 70, 120));
                g.fillRoundRect(sx, sy, sw, sh, 12, 12);
                g.setColor(new Color(30, 50, 90));
                g.fillRoundRect(sx + 4, sy + sh * 2 / 3, sw - 8, sh / 3, 8, 8);
            }
        }
        g.setColor(new Color(200, 200, 205));
        g.fillRect(0, height / 8, width, 4);
    }

    /**
     * 画一帧并转成 YUV 4:2:0。
     *
     * @param n     帧序号，决定车道线的位置
     * @param time  画面上的时间（实时是北京时间，回放是录像里的时间）
     * @param speed 车速
     * @param label 右上角的红色角标，比如"回放"，null 不画
     */
    public void render(long n, LocalDateTime time, double speed, String label) {
        Graphics2D g = frame.createGraphics();
        try {
            g.drawImage(background, 0, 0, null);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            CameraChannel c = CameraChannel.of(channel);
            if (c == CameraChannel.FRONT || c == CameraChannel.REAR) {
                drawLaneMarks(g, n, speed, c == CameraChannel.REAR);
            }
            g.setColor(new Color(0, 0, 0, 150));
            g.fillRect(0, 0, width, small.getSize() + 8);
            g.setColor(Color.WHITE);
            g.setFont(small);
            g.drawString(time.format(TIME) + "  CH" + channel + " " + CameraChannel.labelOf(channel), 5, small.getSize() + 2);
            int pw = g.getFontMetrics().stringWidth(plate);
            g.drawString(plate, width - pw - 5, small.getSize() + 2);
            g.setFont(big);
            String sp = String.format("%.0f km/h", speed);
            int sw = g.getFontMetrics().stringWidth(sp);
            int sy = height - 8 - (c == CameraChannel.FRONT ? height / 12 : 0);
            g.setColor(new Color(0, 0, 0, 120));
            g.fillRect(2, sy - big.getSize(), sw + 10, big.getSize() + 6);
            g.setColor(Color.WHITE);
            g.drawString(sp, 7, sy);
            if (label != null) {
                int lw = g.getFontMetrics().stringWidth(label);
                g.setColor(new Color(220, 40, 40));
                g.fillRect(width - lw - 12, small.getSize() + 12, lw + 8, big.getSize() + 6);
                g.setColor(Color.WHITE);
                g.drawString(label, width - lw - 8, small.getSize() + 10 + big.getSize());
            }
        } finally {
            g.dispose();
        }
        toYuv();
    }

    /**
     * 中间的虚线车道线：车速越快流得越快；后向摄像头往反方向流
     */
    private void drawLaneMarks(Graphics2D g, long n, double speed, boolean reverse) {
        int horizon = height * 45 / 100;
        g.setColor(new Color(240, 240, 230));
        double phase = (n * speed / 30.0) % 1.0;
        if (reverse) {
            phase = 1 - phase;
        }
        for (int i = 0; i < 6; i++) {
            double t0 = (i + phase) / 6.0;
            double t1 = t0 + 0.06;
            int y0 = horizon + (int) ((height - horizon) * t0 * t0);
            int y1 = horizon + (int) ((height - horizon) * Math.min(1, t1 * t1));
            int w = 1 + (int) (6 * t0);
            g.fillRect(width / 2 - w / 2, y0, w, Math.max(1, y1 - y0));
        }
    }

    /**
     * RGB → YUV 4:2:0（BT.601 有限范围）。直接读画布的像素数组，不走 getRGB 的逐像素转换
     */
    private void toYuv() {
        int[] rgb = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < rgb.length; i++) {
            int p = rgb[i];
            int r = (p >> 16) & 0xFF;
            int gg = (p >> 8) & 0xFF;
            int b = p & 0xFF;
            y[i] = (byte) (((66 * r + 129 * gg + 25 * b + 128) >> 8) + 16);
        }
        int cw = width / 2;
        for (int j = 0; j < height / 2; j++) {
            for (int i = 0; i < cw; i++) {
                int p = rgb[(j * 2) * width + i * 2];
                int r = (p >> 16) & 0xFF;
                int gg = (p >> 8) & 0xFF;
                int b = p & 0xFF;
                u[j * cw + i] = (byte) (((-38 * r - 74 * gg + 112 * b + 128) >> 8) + 128);
                v[j * cw + i] = (byte) (((112 * r - 94 * gg - 18 * b + 128) >> 8) + 128);
            }
        }
    }

    /**
     * 最近一次 render 画出来的图（拍照用）
     */
    public BufferedImage image() {
        return frame;
    }

    public byte[] y() {
        return y;
    }

    public byte[] u() {
        return u;
    }

    public byte[] v() {
        return v;
    }
}
