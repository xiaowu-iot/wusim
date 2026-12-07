package io.github.xiaowuiot.wusim.engine.media;

import io.github.xiaowuiot.protocol.jt1078.Jt1078Bodies;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 终端里"存着"的录像：每天 7 点起每半小时一段、每段 15 分钟，每个摄像头通道都有。
 * 列表是按规则算出来的，回放时画面时间从录像开始时间往后走，和列表对得上。
 */
public final class RecordingCatalog {

    /** 一次最多回多少段：列表太长时平台页面也没法看，终端一般也会截断 */
    static final int MAX_ITEMS = 200;
    /** 主码流约 1 Mbps：一段 15 分钟约 110 MB */
    private static final long BYTES_PER_SEGMENT = 15 * 60 * 1_000_000L / 8;
    private static final int AV_TYPE_AV = 0;
    private static final int STORAGE_MAIN = 1;

    private RecordingCatalog() {
    }

    /**
     * 按 0x9205 的条件列出录像
     *
     * @param now 终端当前时间（北京时间）：还没录完的不列出来
     */
    public static List<Jt1078Bodies.Resource> query(Jt1078Bodies.ResourceQuery q, LocalDateTime now) {
        LocalDateTime from = q.start != null ? q.start : now.toLocalDate().atStartOfDay();
        LocalDateTime to = q.end != null ? q.end : now;
        int[] channels = q.channel == 0
                ? Arrays.stream(CameraChannel.values()).mapToInt(CameraChannel::no).toArray()
                : CameraChannel.exists(q.channel) ? new int[]{q.channel} : new int[0];
        List<Jt1078Bodies.Resource> list = new ArrayList<>();
        // 从查询开始那天的 7 点起连续录像，每 15 分钟一段（和多数终端一样不留空档，任意时刻的报警都能回放）；跨天查询也能列出来
        for (LocalDateTime s = from.toLocalDate().atTime(7, 0); s.isBefore(to) && list.size() < MAX_ITEMS; s = s.plusMinutes(15)) {
            if (s.toLocalTime().getHour() < 7) {
                continue;
            }
            LocalDateTime e = s.plusMinutes(15);
            if (e.isBefore(from) || e.isAfter(now)) {
                continue;
            }
            for (int ch : channels) {
                if (list.size() >= MAX_ITEMS) {
                    break;
                }
                list.add(new Jt1078Bodies.Resource(ch, s, e, 0, AV_TYPE_AV, Jt1078Bodies.STREAM_MAIN, STORAGE_MAIN,
                        BYTES_PER_SEGMENT));
            }
        }
        return list;
    }
}
