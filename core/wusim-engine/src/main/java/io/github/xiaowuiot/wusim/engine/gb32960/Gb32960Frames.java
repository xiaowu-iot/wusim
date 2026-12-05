package io.github.xiaowuiot.wusim.engine.gb32960;

import io.github.xiaowuiot.protocol.gb32960.Gb32960;
import io.github.xiaowuiot.protocol.gb32960.GbFrame;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.time.LocalDateTime;

/**
 * 车载终端发出的几种 GB/T 32960 数据包。协议库提供了帧结构和登入、实时数据的编码，登出、心跳的数据单元在这里补上。
 */
public final class Gb32960Frames {

    private Gb32960Frames() {
    }

    /**
     * 车辆登入 0x01：采集时间 | 登入流水号 | ICCID | 可充电储能子系统数 | 系统编码长度
     */
    public static GbFrame login(String vin, LocalDateTime time, int serial, String iccid) {
        return request(Gb32960.LOGIN, vin, Gb32960.Login.encode(time, serial & 0xFFFF, iccid));
    }

    /**
     * 实时信息上报 0x02
     */
    public static GbFrame realtime(String vin, Gb32960.Realtime data) {
        return request(Gb32960.REALTIME, vin, data.encode());
    }

    /**
     * 心跳 0x07：数据单元为空
     */
    public static GbFrame heartbeat(String vin) {
        return request(Gb32960.HEARTBEAT, vin, new byte[0]);
    }

    /**
     * 车辆登出 0x04：登出时间 | 登出流水号（和登入流水号一致）
     */
    public static GbFrame logout(String vin, LocalDateTime time, int serial) {
        ByteBuf b = Unpooled.buffer(8);
        try {
            GbFrame.writeTime(b, time);
            b.writeShort(serial & 0xFFFF);
            return request(Gb32960.LOGOUT, vin, ByteBufUtil.getBytes(b));
        } finally {
            b.release();
        }
    }

    private static GbFrame request(int command, String vin, byte[] data) {
        return new GbFrame(command, GbFrame.CMD, vin, GbFrame.PLAIN, data);
    }

    /**
     * 第 n 台车（从 1 开始）的 VIN：17 位，不含 I、O、Q
     */
    public static String vinOf(int vehicleNo) {
        return "LVHSM" + String.format("%012d", vehicleNo);
    }
}
