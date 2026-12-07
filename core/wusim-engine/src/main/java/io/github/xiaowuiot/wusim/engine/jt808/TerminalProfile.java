package io.github.xiaowuiot.wusim.engine.jt808;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.wusim.engine.fault.Fault;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 一台模拟终端的身份：终端号、车牌、协议版本、开了哪些故障场景。不可变。
 *
 * @param vehicleNo 车号，从 1 开始
 * @param phone     终端手机号（设备号）
 * @param plate     车牌
 * @param version   808 协议版本
 * @param faults    故障场景
 */
public record TerminalProfile(int vehicleNo, String phone, String plate, Jt808Version version, Set<Fault> faults) {

    public static final String MAKER_ID = "XWSIM";
    /** 终端型号：2011 版只有 8 字节，取三个版本都放得下的长度 */
    public static final String MODEL = "VHSIM808";
    /** 车牌颜色：1 蓝色 */
    public static final int PLATE_COLOR_BLUE = 1;
    public static final String HARDWARE_VERSION = "H1.0";
    public static final String FIRMWARE_VERSION = "V1.0.0";

    public TerminalProfile {
        if (!phone.chars().allMatch(Character::isDigit) || phone.length() > 20) {
            throw new IllegalArgumentException("终端号只能是 20 位以内的数字：" + phone);
        }
        if (version != Jt808Version.V2019 && phone.length() > 12) {
            throw new IllegalArgumentException("2011 / 2013 版的终端号最多 12 位：" + phone);
        }
        faults = Collections.unmodifiableSet(faults.isEmpty() ? EnumSet.noneOf(Fault.class) : EnumSet.copyOf(faults));
    }

    public boolean has(Fault fault) {
        return faults.contains(fault);
    }

    /**
     * 终端 ID：2011 / 2013 版 7 字节，2019 版最长 30 字节。苏标报警标识号里的终端 ID 也是 7 字节，统一用 7 位
     */
    public String terminalId() {
        return "S" + lastDigits(6);
    }

    /**
     * IMEI 固定 15 位（2019 版鉴权要带）
     */
    public String imei() {
        return "86" + lastDigits(13);
    }

    /**
     * SIM 卡 ICCID，20 位
     */
    public String iccid() {
        return "8986" + lastDigits(16);
    }

    /**
     * 日志里标识这台车：车号 + 车牌
     */
    public String tag() {
        return "#" + vehicleNo + " " + plate;
    }

    public String describe() {
        String s = version.year() + " 版";
        return faults.isEmpty() ? s : s + "，故障场景：" + faults.stream().map(Fault::label).collect(Collectors.joining("+"));
    }

    /**
     * 终端号的后 n 位，不够时左边补 0
     */
    private String lastDigits(int n) {
        String s = phone.length() >= n ? phone : "0".repeat(n - phone.length()) + phone;
        return s.substring(s.length() - n);
    }

    /**
     * 车牌：前缀 + 5 位，按车号生成，同一个车号每次运行都一样（平台上的档案能对上）
     */
    public static String plateOf(String prefix, int vehicleNo) {
        // 新式车牌的 5 位里第一位常是字母：A~H 轮流，后 4 位是数字
        char letter = (char) ('A' + (vehicleNo - 1) / 10000 % 8);
        return prefix + letter + String.format("%04d", vehicleNo % 10000);
    }
}
