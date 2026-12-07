package io.github.xiaowuiot.wusim.engine.gb28181;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 一台模拟 GB/T 28181 设备的参数。
 *
 * @param vehicleNo         序号（从 1 开始），决定走哪条路线
 * @param deviceId          设备编码（20 位）
 * @param name              设备名称（DeviceInfo、目录里用）
 * @param channels          通道，至少 1 个
 * @param serverHost        平台 SIP 地址
 * @param serverPort        平台 SIP 端口
 * @param platformId        平台 SIP 服务编码（20 位）
 * @param domain            SIP 域（10 位）
 * @param password          注册密码
 * @param tcp               信令走 TCP（否则 UDP）
 * @param expires           注册有效期
 * @param heartbeat         心跳周期
 * @param heartbeatTimeouts 心跳连续失败几次后重新注册
 * @param algorithm         摘要算法：null 跟随平台挑战，MD5 / SHA-256 强制
 * @param version           2016 或 2022
 * @param versionHeader     2022 时注册请求带的版本标识头名（空不带）
 * @param versionValue      版本标识头的值
 * @param catalogPerPacket  目录应答每包几条
 * @param charset           MANSCDP 字符集：GB2312、UTF-8，或 GB2312-UTF8（声明 GB2312 实际按 UTF-8 编码，测平台兼容性）
 * @param localIp           本机地址（写进 Via、Contact、SDP），空则自动取到平台的出口地址
 * @param videoFile         推流用的视频文件（要装 ffmpeg），空用内置测试画面
 * @param positionByChannel 移动位置通知里 DeviceID 用通道编码（否则用设备编码）
 * @param faults            打开的异常开关
 */
public record GbConfig(int vehicleNo, String deviceId, String name, List<Channel> channels,
                       String serverHost, int serverPort, String platformId, String domain, String password,
                       boolean tcp, Duration expires, Duration heartbeat, int heartbeatTimeouts, String algorithm,
                       String version, String versionHeader, String versionValue, int catalogPerPacket, String charset,
                       String localIp, String videoFile, boolean positionByChannel, Set<GbFault> faults) {

    /**
     * 一个通道
     *
     * @param id      通道编码（20 位，类型码一般 131）
     * @param name    名称
     * @param ptzType 1 球机、2 半球、3 固定枪机、4 遥控枪机
     * @param online  目录里报在线
     */
    public record Channel(String id, String name, int ptzType, boolean online) {
    }

    public GbConfig {
        if (deviceId == null || !deviceId.matches("\\d{20}")) {
            throw new IllegalArgumentException("设备编码要 20 位数字：" + deviceId);
        }
        if (platformId == null || !platformId.matches("\\d{20}")) {
            throw new IllegalArgumentException("平台编码要 20 位数字：" + platformId);
        }
        if (domain == null || domain.isBlank()) {
            domain = platformId.substring(0, 10);
        }
        channels = channels == null || channels.isEmpty() ? List.of(defaultChannel(deviceId, 0, name)) : List.copyOf(channels);
        name = name == null || name.isBlank() ? "Wusim " + deviceId.substring(14) : name;
        password = password == null ? "" : password;
        expires = expires == null || expires.isZero() || expires.isNegative() ? Duration.ofSeconds(3600) : expires;
        heartbeat = heartbeat == null || heartbeat.isZero() || heartbeat.isNegative() ? Duration.ofSeconds(60) : heartbeat;
        heartbeatTimeouts = heartbeatTimeouts <= 0 ? 3 : heartbeatTimeouts;
        algorithm = algorithm == null || algorithm.isBlank() || "auto".equalsIgnoreCase(algorithm) ? null : algorithm.toUpperCase(Locale.ROOT);
        version = "2022".equals(version) ? "2022" : "2016";
        catalogPerPacket = Math.max(1, catalogPerPacket);
        charset = charset == null || charset.isBlank() ? "GB2312" : charset.toUpperCase(Locale.ROOT);
        faults = faults == null ? Set.of() : Set.copyOf(faults);
    }

    /**
     * 通道编码：前 10 位同设备，类型码换成 131。
     * <ul>
     *   <li>IPC（类型码 132）：序号同设备，多通道时依次加 1</li>
     *   <li>NVR 等其他类型：序号 = 设备序号后 5 位 × 100 + 通道号（从 1 起），不和同序号的 IPC 撞号</li>
     * </ul>
     */
    public static String channelId(String deviceId, int index) {
        long deviceSerial = Long.parseLong(deviceId.substring(13));
        long serial = "132".equals(deviceId.substring(10, 13))
                ? deviceSerial + index
                : deviceSerial % 100_000 * 100 + index + 1;
        return deviceId.substring(0, 10) + "131" + String.format("%07d", serial % 10_000_000);
    }

    public static Channel defaultChannel(String deviceId, int index, String deviceName) {
        String n = deviceName == null || deviceName.isBlank() ? "Camera" : deviceName;
        return new Channel(channelId(deviceId, index), index == 0 ? n : n + "-" + (index + 1), 1, true);
    }

    public boolean has(GbFault f) {
        return faults.contains(f);
    }

    /** 通道编码对应的通道，没有返回 null */
    public Channel channel(String id) {
        for (Channel c : channels) {
            if (c.id().equals(id)) {
                return c;
            }
        }
        return null;
    }

    public String transportName() {
        return tcp ? "TCP" : "UDP";
    }
}
