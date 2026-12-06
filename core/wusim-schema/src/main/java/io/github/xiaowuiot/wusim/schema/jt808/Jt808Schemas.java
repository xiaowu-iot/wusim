package io.github.xiaowuiot.wusim.schema.jt808;

import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.wusim.schema.FieldDef;
import io.github.xiaowuiot.wusim.schema.MessageDef;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * JT/T 808 终端侧（上行）消息的表单描述。
 * <p>
 * 消息清单取自协议库的 {@link MessageId}（终端 → 平台的都列出来），有表单的标 buildable，其余只能解析。
 * 多语言键：消息 {@code jt808.m.0200}、分组 {@code jt808.g.loc}、字段 {@code jt808.f.lat}、选项 {@code jt808.o.<字段>.<值>}、
 * 报警位 {@code jt808.alarm.<位>}、状态位 {@code jt808.status.<位>}、附加信息 {@code jt808.x.<ID>}。
 */
public final class Jt808Schemas {

    public static final List<String> ALL = List.of("2011", "2013", "2019");
    public static final String CUSTOM = "custom";

    /** 分组键 → 中文名，顺序就是界面上的顺序 */
    public static final Map<String, String> GROUPS = new LinkedHashMap<>();

    static {
        GROUPS.put("mgmt", "终端管理");
        GROUPS.put("loc", "位置报警");
        GROUPS.put("media", "多媒体");
        GROUPS.put("other", "其他");
        GROUPS.put("custom", "自定义");
    }

    private static final String[] ALARMS = {"紧急", "超速", "疲劳", "危险驾驶", "GNSS故障", "天线断", "天线短路", "主电欠压",
            "主电掉电", "显示屏故障", "TTS故障", "摄像头故障", "IC卡故障", "超速预警", "疲劳预警", "违规行驶", "胎压预警", "右转盲区",
            "累计超时", "超时停车", "进出区域", "进出路线", "路段时间", "路线偏离", "VSS故障", "油量异常", "被盗", "非法点火", "非法位移",
            "碰撞预警", "侧翻预警", "非法开门"};
    private static final String[] STATUS = {"ACC开", "已定位", "南纬", "西经", "停运", "经纬加密", "前撞预警", "车道偏离",
            "载货状态", "载货状态", "油路断开", "电路断开", "车门加锁", "前门开", "中门开", "后门开", "驾驶门开", "门5开",
            "GPS", "北斗", "GLONASS", "Galileo", "行驶中"};

    private final Map<String, MessageDef> defs = new LinkedHashMap<>();

    public Jt808Schemas() {
        put("0x0001", "mgmt", ALL,
                FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1),
                FieldDef.of("replyId", "hex", "jt808.f.replyId", "应答 ID").len(2).def("8103"),
                result());
        put("0x0002", "mgmt", ALL);
        put("0x0003", "mgmt", ALL);
        put("0x0004", "mgmt", List.of("2019"));
        put("0x0100", "mgmt", ALL,
                FieldDef.of("province", "number", "jt808.f.province", "省域 ID").range(0, 65535).def(44)
                        .help("jt808.h.province", "GB/T 2260 行政区划代码前两位，比如广东 44"),
                FieldDef.of("city", "number", "jt808.f.city", "市县域 ID").range(0, 65535).def(300)
                        .help("jt808.h.city", "行政区划代码后四位"),
                FieldDef.of("makerId", "text", "jt808.f.makerId", "制造商 ID").lenByVersion(5, 5, 11).def("XWSIM"),
                FieldDef.of("model", "text", "jt808.f.model", "终端型号").lenByVersion(8, 20, 30).def("VHSIM808"),
                FieldDef.of("terminalId", "text", "jt808.f.terminalId", "终端 ID").lenByVersion(7, 7, 30).def("S000001"),
                FieldDef.of("plateColor", "select", "jt808.f.plateColor", "车牌颜色").def("1")
                        .option("0", "jt808.o.plateColor.0", "未上牌").option("1", "jt808.o.plateColor.1", "蓝色")
                        .option("2", "jt808.o.plateColor.2", "黄色").option("3", "jt808.o.plateColor.3", "黑色")
                        .option("4", "jt808.o.plateColor.4", "白色").option("5", "jt808.o.plateColor.5", "绿色")
                        .option("9", "jt808.o.plateColor.9", "其他"),
                FieldDef.of("plate", "text", "jt808.f.plate", "车牌").def("粤BA0001")
                        .help("jt808.h.plate", "车牌颜色为 0 时填 VIN"));
        put("0x0102", "mgmt", ALL,
                FieldDef.of("authCode", "text", "jt808.f.authCode", "鉴权码").def("${authCode}")
                        .help("jt808.h.authCode", "注册应答里平台给的；${authCode} 表示用当前设备保存的"),
                FieldDef.of("imei", "text", "jt808.f.imei", "IMEI").len(15).versions("2019").def("860000000000001"),
                FieldDef.of("softwareVersion", "text", "jt808.f.softwareVersion", "软件版本号").len(20).versions("2019").def("V1.0.0"));
        put("0x0108", "mgmt", ALL,
                FieldDef.of("upgradeType", "select", "jt808.f.upgradeType", "升级类型").def("0")
                        .option("0", "jt808.o.upgradeType.0", "终端").option("12", "jt808.o.upgradeType.12", "道路运输证 IC 卡读卡器")
                        .option("52", "jt808.o.upgradeType.52", "北斗卫星定位模块"),
                FieldDef.of("upgradeResult", "select", "jt808.f.upgradeResult", "升级结果").def("0")
                        .option("0", "jt808.o.upgradeResult.0", "成功").option("1", "jt808.o.upgradeResult.1", "失败")
                        .option("2", "jt808.o.upgradeResult.2", "取消"));
        put("0x0200", "loc", ALL, locationFields().toArray(FieldDef[]::new));
        List<FieldDef> withReply = new ArrayList<>();
        withReply.add(FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1));
        withReply.addAll(locationFields());
        put("0x0201", "loc", ALL, withReply.toArray(FieldDef[]::new));
        put("0x0500", "loc", ALL, withReply.toArray(FieldDef[]::new));
        put("0x0704", "loc", List.of("2013", "2019"),
                FieldDef.of("batchType", "select", "jt808.f.batchType", "位置数据类型").def("1")
                        .option("0", "jt808.o.batchType.0", "正常位置批量汇报").option("1", "jt808.o.batchType.1", "盲区补报"),
                FieldDef.of("items", "list", "jt808.f.items", "位置汇报数据项").item(locationFields().toArray(FieldDef[]::new))
                        .def(List.of(locationDefaults(), locationDefaults())));
        put("0x0900", "other", ALL,
                FieldDef.of("passType", "number", "jt808.f.passType", "透传消息类型").range(0, 255).def(0xF0)
                        .help("jt808.h.passType", "0x00 GNSS 详细定位数据、0x0B 道路运输证 IC 卡、0x41 串口 1、0x42 串口 2、0xF0~0xFF 自定义"),
                FieldDef.of("content", "hex", "jt808.f.content", "透传内容").def("01020304"));
        defs.put(CUSTOM, new MessageDef(CUSTOM, "jt808.m.custom", "自定义消息", "custom", "up", ALL, true, List.of(
                FieldDef.of("msgId", "hex", "jt808.f.msgId", "消息 ID").len(2).def("0F01"),
                FieldDef.of("body", "hex", "jt808.f.body", "消息体").def("")
                        .help("jt808.h.body", "直接写消息体的十六进制，工具加消息头、转义和校验"))));
    }

    private void put(String id, String group, List<String> versions, FieldDef... fields) {
        int n = Integer.parseInt(id.substring(2), 16);
        defs.put(id, new MessageDef(id, "jt808.m." + id.substring(2), MessageId.name(n), group, "up", versions, true, List.of(fields)));
    }

    private static FieldDef result() {
        return FieldDef.of("result", "select", "jt808.f.result", "结果").def("0")
                .option("0", "jt808.o.result.0", "成功/确认").option("1", "jt808.o.result.1", "失败")
                .option("2", "jt808.o.result.2", "消息有误").option("3", "jt808.o.result.3", "不支持");
    }

    /** 位置基本信息 + 附加信息，0x0200 / 0x0201 / 0x0500 / 0x0704 共用 */
    static List<FieldDef> locationFields() {
        FieldDef alarm = FieldDef.of("alarm", "bits", "jt808.f.alarm", "报警标志").size(32).def(0);
        for (int i = 0; i < 32; i++) {
            String[] v = i == 13 || i == 14 ? new String[]{"2013", "2019"} : i >= 15 && i <= 17 ? new String[]{"2019"} : null;
            alarm.bit(i, "jt808.alarm." + i, ALARMS[i], null, v);
        }
        FieldDef status = FieldDef.of("status", "bits", "jt808.f.status", "状态").size(32).def(0x000C0003L);
        for (int i = 0; i < 32; i++) {
            String name = i < STATUS.length ? STATUS[i] : "保留";
            String key = i < STATUS.length ? "jt808.status." + i : "jt808.status.reserved";
            Boolean auto = i == 2 || i == 3 ? Boolean.TRUE : null;
            String[] v = i == 6 || i == 7 || i == 22 ? new String[]{"2019"} : i >= 18 && i <= 21 ? new String[]{"2013", "2019"} : null;
            status.bit(i, key, name, auto, v);
        }
        return List.of(alarm, status,
                FieldDef.of("lat", "decimal", "jt808.f.lat", "纬度").scale(6).range(-90, 90).def(22.543096)
                        .help("jt808.h.latlng", "负数表示南纬 / 西经，状态位里的南纬、西经自动设置"),
                FieldDef.of("lng", "decimal", "jt808.f.lng", "经度").scale(6).range(-180, 180).def(114.057865),
                FieldDef.of("altitude", "number", "jt808.f.altitude", "高程").range(0, 65535).unit("m").def(30),
                FieldDef.of("speed", "decimal", "jt808.f.speed", "速度").scale(1).range(0, 6553).unit("km/h").def(45.5),
                FieldDef.of("direction", "number", "jt808.f.direction", "方向").range(0, 359).unit("°").def(90),
                FieldDef.of("time", "time", "jt808.f.time", "时间").def("")
                        .help("jt808.h.time", "空着用当前时间（设备时区，默认北京时间）"),
                extras());
    }

    static Map<String, Object> locationDefaults() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (FieldDef f : locationFields()) {
            m.put(f.key, f.def);
        }
        return m;
    }

    private static FieldDef extras() {
        FieldDef f = FieldDef.of("extras", "variants", "jt808.f.extras", "附加信息");
        f.variant("0x01", "jt808.x.01", "里程",
                FieldDef.of("value", "decimal", "jt808.f.mileage", "里程").scale(1).range(0, 429496729).unit("km").def(12345.6));
        f.variant("0x02", "jt808.x.02", "油量",
                FieldDef.of("value", "decimal", "jt808.f.fuel", "油量").scale(1).range(0, 6553).unit("L").def(45.0));
        f.variant("0x03", "jt808.x.03", "行驶记录速度",
                FieldDef.of("value", "decimal", "jt808.f.recorderSpeed", "行驶记录功能获取的速度").scale(1).range(0, 6553).unit("km/h").def(45.0));
        f.variant("0x04", "jt808.x.04", "人工确认报警事件 ID",
                FieldDef.of("value", "number", "jt808.f.eventId", "事件 ID").range(0, 65535).def(1));
        f.variant("0x06", "jt808.x.06", "车厢温度",
                FieldDef.of("value", "number", "jt808.f.temperature", "温度").range(-32767, 32767).unit("°C").def(5));
        f.variant("0x11", "jt808.x.11", "超速报警附加信息",
                FieldDef.of("posType", "select", "jt808.f.posType", "位置类型").def("0")
                        .option("0", "jt808.o.posType.0", "无特定位置").option("1", "jt808.o.posType.1", "圆形区域")
                        .option("2", "jt808.o.posType.2", "矩形区域").option("3", "jt808.o.posType.3", "多边形区域")
                        .option("4", "jt808.o.posType.4", "路段"),
                FieldDef.of("areaId", "number", "jt808.f.areaId", "区域或路段 ID").range(0, 4294967295L).def(0)
                        .help("jt808.h.areaId", "位置类型为 0 时不发送"));
        f.variant("0x12", "jt808.x.12", "进出区域/路线报警附加信息",
                FieldDef.of("posType", "select", "jt808.f.posType", "位置类型").def("1")
                        .option("1", "jt808.o.posType.1", "圆形区域").option("2", "jt808.o.posType.2", "矩形区域")
                        .option("3", "jt808.o.posType.3", "多边形区域").option("4", "jt808.o.posType.4", "路线"),
                FieldDef.of("areaId", "number", "jt808.f.areaId", "区域或路段 ID").range(0, 4294967295L).def(1),
                FieldDef.of("inOut", "select", "jt808.f.inOut", "方向").def("0")
                        .option("0", "jt808.o.inOut.0", "进").option("1", "jt808.o.inOut.1", "出"));
        f.variant("0x13", "jt808.x.13", "路段行驶时间不足/过长",
                FieldDef.of("roadId", "number", "jt808.f.roadId", "路段 ID").range(0, 4294967295L).def(1),
                FieldDef.of("seconds", "number", "jt808.f.seconds", "路段行驶时间").range(0, 65535).unit("s").def(60),
                FieldDef.of("tooLong", "select", "jt808.f.tooLong", "结果").def("0")
                        .option("0", "jt808.o.tooLong.0", "不足").option("1", "jt808.o.tooLong.1", "过长"));
        FieldDef signal = FieldDef.of("value", "bits", "jt808.f.signal", "扩展车辆信号状态位").size(32).def(0);
        String[] sig = {"近光灯", "远光灯", "右转向灯", "左转向灯", "制动", "倒挡", "雾灯", "示廓灯", "喇叭", "空调", "空挡", "缓速器",
                "ABS", "加热器", "离合器"};
        for (int i = 0; i < 32; i++) {
            signal.bit(i, i < sig.length ? "jt808.signal." + i : "jt808.status.reserved", i < sig.length ? sig[i] : "保留");
        }
        f.variant("0x25", "jt808.x.25", "扩展车辆信号状态位", signal);
        f.variant("0x2A", "jt808.x.2A", "IO 状态位",
                FieldDef.of("value", "bits", "jt808.f.io", "IO 状态").size(16).def(0)
                        .bit(0, "jt808.io.0", "深度休眠").bit(1, "jt808.io.1", "休眠"));
        f.variant("0x2B", "jt808.x.2B", "模拟量",
                FieldDef.of("ad0", "number", "jt808.f.ad0", "AD0").range(0, 65535).def(0),
                FieldDef.of("ad1", "number", "jt808.f.ad1", "AD1").range(0, 65535).def(0));
        f.variant("0x30", "jt808.x.30", "无线通信网络信号强度",
                FieldDef.of("value", "number", "jt808.f.signalStrength", "信号强度").range(0, 255).def(25));
        f.variant("0x31", "jt808.x.31", "GNSS 定位卫星数",
                FieldDef.of("value", "number", "jt808.f.satellites", "卫星数").range(0, 255).def(12));
        f.variant("raw", "jt808.x.raw", "其他（按十六进制）",
                FieldDef.of("rawId", "hex", "jt808.f.rawId", "附加信息 ID").len(1).def("E1"),
                FieldDef.of("rawValue", "hex", "jt808.f.rawValue", "内容").def("00000001"));
        List<Map<String, Object>> def = new ArrayList<>();
        def.add(Map.of("id", "0x01", "value", 12345.6));
        def.add(Map.of("id", "0x30", "value", 25));
        def.add(Map.of("id", "0x31", "value", 12));
        return f.def(def);
    }

    /** 有表单的消息 */
    public MessageDef get(String id) {
        return defs.get(normalize(id));
    }

    public static String normalize(String id) {
        if (id == null) {
            return null;
        }
        if (CUSTOM.equalsIgnoreCase(id)) {
            return CUSTOM;
        }
        String s = id.trim().replaceFirst("(?i)^0x", "");
        try {
            return String.format("0x%04X", Integer.parseInt(s, 16));
        } catch (NumberFormatException e) {
            return id;
        }
    }

    /**
     * 消息树：终端 → 平台的全部消息按分组列出来（有表单的可以生成，其他只能解析），最后是自定义
     */
    public List<MessageDef> catalog() {
        Map<Integer, String> ids = new TreeMap<>();
        for (java.lang.reflect.Field f : MessageId.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) {
                try {
                    int id = f.getInt(null);
                    if (id < 0x8000) {
                        ids.put(id, MessageId.name(id));
                    }
                } catch (IllegalAccessException e) {
                    // 忽略
                }
            }
        }
        for (MessageDef d : defs.values()) {
            if (!CUSTOM.equals(d.id())) {
                ids.putIfAbsent(Integer.parseInt(d.id().substring(2), 16), d.name());
            }
        }
        List<MessageDef> list = new ArrayList<>();
        for (String g : GROUPS.keySet()) {
            for (Map.Entry<Integer, String> e : ids.entrySet()) {
                String id = String.format("0x%04X", e.getKey());
                MessageDef d = defs.get(id);
                String group = d != null ? d.group() : groupOf(e.getKey());
                if (!group.equals(g)) {
                    continue;
                }
                list.add(d != null ? new MessageDef(d.id(), d.i18n(), d.name(), d.group(), d.direction(), d.versions(), true, null)
                        : new MessageDef(id, "jt808.m." + id.substring(2), e.getValue(), group, "up", ALL, false, null));
            }
        }
        MessageDef c = defs.get(CUSTOM);
        list.add(new MessageDef(c.id(), c.i18n(), c.name(), c.group(), c.direction(), c.versions(), true, null));
        return list;
    }

    private static String groupOf(int id) {
        if (id <= 0x0110) {
            return "mgmt";
        }
        if (id == 0x0200 || id == 0x0201 || id == 0x0500 || id == 0x0704 || id == 0x0705) {
            return "loc";
        }
        if (id >= 0x0800 && id < 0x0900) {
            return "media";
        }
        return "other";
    }
}
