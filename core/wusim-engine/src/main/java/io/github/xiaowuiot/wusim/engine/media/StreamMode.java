package io.github.xiaowuiot.wusim.engine.media;

/**
 * 推什么流。实时流对应 0x9101 的数据类型，回放对应 0x9201。
 */
public enum StreamMode {

    /** 数据类型 0：音视频 */
    AV(true, true, "音视频"),
    /** 数据类型 1：只推视频 */
    VIDEO(true, false, "视频"),
    /** 数据类型 2：双向对讲，平台下发的声音回声回去 */
    TALK(false, true, "对讲"),
    /** 数据类型 3：监听，只推声音 */
    LISTEN(false, true, "监听"),
    /** 数据类型 4：中心广播，只收平台的声音，上行发静音维持连接 */
    BROADCAST(false, true, "广播"),
    /** 0x9201 录像回放 */
    PLAYBACK(true, true, "回放");

    private final boolean video;
    private final boolean audio;
    private final String label;

    StreamMode(boolean video, boolean audio, String label) {
        this.video = video;
        this.audio = audio;
        this.label = label;
    }

    public boolean video() {
        return video;
    }

    public boolean audio() {
        return audio;
    }

    public String label() {
        return label;
    }

    /**
     * 平台会往这条连接下发声音
     */
    public boolean downlinkAudio() {
        return this == TALK || this == BROADCAST;
    }

    /**
     * @return 不认识的数据类型返回 null
     */
    public static StreamMode ofDataType(int dataType) {
        return switch (dataType) {
            case 0 -> AV;
            case 1 -> VIDEO;
            case 2 -> TALK;
            case 3 -> LISTEN;
            case 4 -> BROADCAST;
            default -> null;
        };
    }
}
