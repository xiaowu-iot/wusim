package io.github.xiaowuiot.wusim.core.device;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.xiaowuiot.wusim.core.Core;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 设备列表和连接配置，存在 {@code 数据目录/devices.json}。每次改动整份重写（先写临时文件再改名，写一半断电也不会坏）。
 */
public final class DeviceStore {

    /** 新建设备默认用的平台连接 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Connection {
        public String name = "";
        public String host = "127.0.0.1";
        public int port = 7808;
        /** 位置上报间隔，秒 */
        public int reportInterval = 10;
        /** 心跳间隔，秒 */
        public int heartbeatInterval = 30;
    }

    /** 一台设备的档案 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Device {
        public String phone;
        public String plate;
        public String version = "2019";
        public String host;
        public int port;
        public int vehicleNo;
        public int reportInterval = 10;
        public int heartbeatInterval = 30;
        public boolean activeSafety;
        public boolean video = true;
        public long createdAt;
        /** jt808 或 gb32960（新能源车：phone 存的是 VIN） */
        public String protocol = "jt808";
        /** 开启的故障场景（Fault 的命令行名：backfill、overspeed……） */
        public List<String> faults = new ArrayList<>();
        /** 故障场景节奏：1 默认，0.1 压缩到十分之一（演示用） */
        public double faultScale = 1;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Data {
        public Connection connection = new Connection();
        public int nextVehicleNo = 1;
        public List<Device> devices = new ArrayList<>();
    }

    private static final ObjectMapper JSON = Core.JSON.copy().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;

    public DeviceStore(Path dataDir) {
        this.file = dataDir.resolve("devices.json");
    }

    public Data load() {
        if (!Files.isRegularFile(file)) {
            return new Data();
        }
        try {
            Data d = JSON.readValue(file.toFile(), Data.class);
            if (d.connection == null) {
                d.connection = new Connection();
            }
            if (d.devices == null) {
                d.devices = new ArrayList<>();
            }
            d.devices.removeIf(x -> x == null || x.phone == null);
            return d;
        } catch (IOException e) {
            // 文件坏了：留一份备份，从空列表开始，不让程序起不来
            Core.log("devices.json 读不出来（" + e.getMessage() + "），已备份为 devices.json.bad，从空列表开始");
            try {
                Files.copy(file, file.resolveSibling("devices.json.bad"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {
                // 备份失败也继续
            }
            return new Data();
        }
    }

    public synchronized void save(Data d) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("devices.json.tmp");
            JSON.writeValue(tmp.toFile(), d);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            Core.log("保存 devices.json 失败：" + e.getMessage());
        }
    }

    public Path file() {
        return file;
    }
}
