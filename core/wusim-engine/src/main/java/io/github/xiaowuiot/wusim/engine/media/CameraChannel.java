package io.github.xiaowuiot.wusim.engine.media;

/**
 * 模拟终端的摄像头通道。真实车载终端通常 4~8 路，这里固定 4 路，覆盖最常见的布置。
 */
public enum CameraChannel {

    FRONT(1, "前向"),
    DRIVER(2, "驾驶员"),
    CABIN(3, "车内"),
    REAR(4, "后向");

    /** 对讲、监听不对应摄像头，按惯例用 36 号逻辑通道 */
    public static final int TALK_CHANNEL = 36;

    private final int no;
    private final String label;

    CameraChannel(int no, String label) {
        this.no = no;
        this.label = label;
    }

    public int no() {
        return no;
    }

    public String label() {
        return label;
    }

    /**
     * @return 不存在的通道返回 null
     */
    public static CameraChannel of(int no) {
        for (CameraChannel c : values()) {
            if (c.no == no) {
                return c;
            }
        }
        return null;
    }

    public static boolean exists(int no) {
        return of(no) != null;
    }

    public static String labelOf(int no) {
        CameraChannel c = of(no);
        return c != null ? c.label : no == TALK_CHANNEL ? "对讲" : "通道" + no;
    }
}
