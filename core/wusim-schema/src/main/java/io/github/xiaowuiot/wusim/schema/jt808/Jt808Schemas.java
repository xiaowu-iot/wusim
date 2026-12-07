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
        put("0x0005", "mgmt", ALL,
                FieldDef.of("originalSerial", "number", "jt808.f.originalSerial", "原始消息流水号").range(0, 65535).def(1),
                FieldDef.of("packetNos", "text", "jt808.f.packetNos", "重传包序号").def("1,2")
                        .help("jt808.h.packetNos", "逗号分隔；2019 版包数是 WORD，之前是 BYTE"));
        put("0x0104", "mgmt", ALL,
                FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1),
                FieldDef.of("params", "list", "jt808.f.params", "参数项").item(
                        FieldDef.of("paramId", "hex", "jt808.f.paramId", "参数 ID").len(4).def("00000001"),
                        FieldDef.of("paramType", "select", "jt808.f.paramType", "类型").def("dword")
                                .option("byte", "jt808.o.paramType.byte", "BYTE").option("word", "jt808.o.paramType.word", "WORD")
                                .option("dword", "jt808.o.paramType.dword", "DWORD").option("string", "jt808.o.paramType.string", "STRING")
                                .option("bytes", "jt808.o.paramType.bytes", "BYTE[n]（十六进制）"),
                        FieldDef.of("value", "text", "jt808.f.paramValue", "参数值").def("30"))
                        .def(List.of(Map.of("paramId", "00000001", "paramType", "dword", "value", "30"),
                                Map.of("paramId", "00000029", "paramType", "dword", "value", "10"),
                                Map.of("paramId", "00000013", "paramType", "string", "value", "127.0.0.1"))));
        put("0x0107", "mgmt", List.of("2013", "2019"),
                FieldDef.of("terminalType", "bits", "jt808.f.terminalType", "终端类型").size(16).def(0b0000_0000_0000_0110)
                        .bit(0, "jt808.tt.0", "客运车辆").bit(1, "jt808.tt.1", "危险品车辆").bit(2, "jt808.tt.2", "普通货运")
                        .bit(3, "jt808.tt.3", "出租车辆").bit(6, "jt808.tt.6", "硬盘录像").bit(7, "jt808.tt.7", "分体机"),
                FieldDef.of("makerId", "text", "jt808.f.makerId", "制造商 ID").lenByVersion(5, 5, 11).def("XWSIM"),
                FieldDef.of("model", "text", "jt808.f.model", "终端型号").lenByVersion(20, 20, 30).def("VHSIM808"),
                FieldDef.of("terminalId", "text", "jt808.f.terminalId", "终端 ID").lenByVersion(7, 7, 30).def("S000001"),
                FieldDef.of("iccid", "text", "jt808.f.iccid", "SIM 卡 ICCID").len(10).def("89860000000000000001")
                        .help("jt808.h.iccid", "BCD 10 字节，20 位数字"),
                FieldDef.of("hardwareVersion", "text", "jt808.f.hardwareVersion", "硬件版本号").def("H1.0"),
                FieldDef.of("firmwareVersion", "text", "jt808.f.firmwareVersion", "固件版本号").def("V1.0.0"),
                FieldDef.of("gnssAttr", "bits", "jt808.f.gnssAttr", "GNSS 模块属性").size(8).def(0b0011)
                        .bit(0, "jt808.gnss.0", "GPS").bit(1, "jt808.gnss.1", "北斗").bit(2, "jt808.gnss.2", "GLONASS")
                        .bit(3, "jt808.gnss.3", "Galileo"),
                FieldDef.of("commAttr", "bits", "jt808.f.commAttr", "通信模块属性").size(8).def(0b0010_0000)
                        .bit(0, "jt808.comm.0", "GPRS").bit(1, "jt808.comm.1", "CDMA").bit(2, "jt808.comm.2", "TD-SCDMA")
                        .bit(3, "jt808.comm.3", "WCDMA").bit(4, "jt808.comm.4", "CDMA2000").bit(5, "jt808.comm.5", "TD-LTE")
                        .bit(7, "jt808.comm.7", "其他"));
        put("0x0301", "other", List.of("2011", "2013"),
                FieldDef.of("eventId", "number", "jt808.f.eventId", "事件 ID").range(0, 255).def(1));
        put("0x0302", "other", List.of("2011", "2013"),
                FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1),
                FieldDef.of("answerId", "number", "jt808.f.answerId", "答案 ID").range(0, 255).def(1));
        put("0x0303", "other", List.of("2011", "2013"),
                FieldDef.of("infoType", "number", "jt808.f.infoType", "信息类型").range(0, 255).def(1),
                FieldDef.of("subscribe", "select", "jt808.f.subscribe", "点播/取消").def("1")
                        .option("0", "jt808.o.subscribe.0", "取消").option("1", "jt808.o.subscribe.1", "点播"));
        put("0x0700", "other", ALL,
                FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1),
                FieldDef.of("command", "hex", "jt808.f.recorderCommand", "命令字").len(1).def("01"),
                FieldDef.of("data", "hex", "jt808.f.recorderData", "数据块").def("AA75010000000000"));
        put("0x0701", "other", ALL,
                FieldDef.of("content", "hex", "jt808.f.waybill", "电子运单内容").def("01020304"));
        put("0x0702", "other", List.of("2013", "2019"),
                FieldDef.of("cardStatus", "select", "jt808.f.cardStatus", "状态").def("1")
                        .option("1", "jt808.o.cardStatus.1", "插卡（上班）").option("2", "jt808.o.cardStatus.2", "拔卡（下班）"),
                FieldDef.of("time", "time", "jt808.f.time", "时间").def(""),
                FieldDef.of("readResult", "select", "jt808.f.readResult", "IC 卡读取结果").def("0")
                        .option("0", "jt808.o.readResult.0", "读卡成功").option("1", "jt808.o.readResult.1", "卡片密钥认证未通过")
                        .option("2", "jt808.o.readResult.2", "卡片已被锁定").option("3", "jt808.o.readResult.3", "卡片被拔出")
                        .option("4", "jt808.o.readResult.4", "数据校验错误"),
                FieldDef.of("driverName", "text", "jt808.f.driverName", "驾驶员姓名").def("张三"),
                FieldDef.of("certNo", "text", "jt808.f.certNo", "从业资格证编码").len(20).def("440300198801010000"),
                FieldDef.of("authority", "text", "jt808.f.authority", "发证机构").def("深圳市交通运输局"),
                FieldDef.of("validUntil", "text", "jt808.f.validUntil", "证件有效期").def("2030-12-31")
                        .help("jt808.h.validUntil", "yyyy-MM-dd"),
                FieldDef.of("idCard", "text", "jt808.f.idCard", "驾驶员身份证号").len(20).versions("2019").def("440300198801010000"));
        put("0x0705", "loc", List.of("2013", "2019"),
                FieldDef.of("receiveTime", "text", "jt808.f.receiveTime", "接收时间").def("1020300000")
                        .help("jt808.h.receiveTime", "hhmmssmsms，BCD 5 字节：时分秒 + 毫秒（4 位）"),
                FieldDef.of("canItems", "list", "jt808.f.canItems", "CAN 数据项").item(
                        FieldDef.of("canId", "hex", "jt808.f.canId", "CAN ID（含通道、帧类型位）").len(4).def("18FEF100"),
                        FieldDef.of("canData", "hex", "jt808.f.canData", "数据").len(8).def("0102030405060708"))
                        .def(List.of(Map.of("canId", "18FEF100", "canData", "0102030405060708"))));
        put("0x0800", "media", ALL, mediaHead());
        List<FieldDef> media = new ArrayList<>(List.of(mediaHead()));
        media.addAll(locationFields().stream().filter(f -> !f.key.equals("extras")).toList());
        media.add(FieldDef.of("mediaData", "hex", "jt808.f.mediaData", "多媒体数据包").def("FFD8FFE000104A464946"));
        put("0x0801", "media", List.of("2013", "2019"), media.toArray(FieldDef[]::new));
        put("0x0805", "media", ALL,
                FieldDef.of("replySerial", "number", "jt808.f.replySerial", "应答流水号").range(0, 65535).def(1),
                FieldDef.of("cameraResult", "select", "jt808.f.cameraResult", "结果").def("0")
                        .option("0", "jt808.o.cameraResult.0", "成功").option("1", "jt808.o.cameraResult.1", "失败")
                        .option("2", "jt808.o.cameraResult.2", "通道不支持"),
                FieldDef.of("mediaIds", "text", "jt808.f.mediaIds", "多媒体 ID 列表").def("1,2")
                        .help("jt808.h.mediaIds", "逗号分隔，结果为成功时才发送"));
        put("0x0901", "other", ALL,
                FieldDef.of("content", "hex", "jt808.f.compressed", "要压缩的数据").def("0102030405060708")
                        .help("jt808.h.compressed", "填压缩前的十六进制，工具用 GZIP 压缩后发送"));
        put("0x0A00", "other", List.of("2013", "2019"),
                FieldDef.of("rsaE", "number", "jt808.f.rsaE", "RSA 公钥 e").range(0, 4294967295L).def(65537),
                FieldDef.of("rsaN", "hex", "jt808.f.rsaN", "RSA 公钥 n").len(128).def("00".repeat(127) + "01"));
        defs.put(CUSTOM, new MessageDef(CUSTOM, "jt808.m.custom", "自定义消息", "custom", "up", ALL, true, List.of(
                FieldDef.of("msgId", "hex", "jt808.f.msgId", "消息 ID").len(2).def("0F01"),
                FieldDef.of("body", "hex", "jt808.f.body", "消息体").def("")
                        .help("jt808.h.body", "直接写消息体的十六进制，工具加消息头、转义和校验"),
                FieldDef.of("rows", "list", "jt808.f.rows", "按字段拼").help("jt808.h.rows", "有字段时按字段拼，忽略上面的十六进制")
                        .item(FieldDef.of("rowType", "select", "jt808.f.rowType", "类型").def("word")
                                        .option("byte", "jt808.o.paramType.byte", "BYTE").option("word", "jt808.o.paramType.word", "WORD")
                                        .option("dword", "jt808.o.paramType.dword", "DWORD").option("bcd", "jt808.o.rowType.bcd", "BCD[n]")
                                        .option("string", "jt808.o.rowType.string", "STRING（GBK）")
                                        .option("bytes", "jt808.o.paramType.bytes", "BYTE[n]（十六进制）"),
                                FieldDef.of("rowLen", "number", "jt808.f.rowLen", "长度 n").range(0, 1023).def(0)
                                        .help("jt808.h.rowLen", "BCD、STRING 的固定字节数，0 表示按内容"),
                                FieldDef.of("value", "text", "jt808.f.rowValue", "值").def("1"))
                        .def(List.of()))));
    }

    private static FieldDef[] mediaHead() {
        return new FieldDef[]{
                FieldDef.of("mediaId", "number", "jt808.f.mediaId", "多媒体数据 ID").range(1, 4294967295L).def(1),
                FieldDef.of("mediaType", "select", "jt808.f.mediaType", "多媒体类型").def("0")
                        .option("0", "jt808.o.mediaType.0", "图像").option("1", "jt808.o.mediaType.1", "音频")
                        .option("2", "jt808.o.mediaType.2", "视频"),
                FieldDef.of("mediaFormat", "select", "jt808.f.mediaFormat", "编码格式").def("0")
                        .option("0", "jt808.o.mediaFormat.0", "JPEG").option("1", "jt808.o.mediaFormat.1", "TIF")
                        .option("2", "jt808.o.mediaFormat.2", "MP3").option("3", "jt808.o.mediaFormat.3", "WAV")
                        .option("4", "jt808.o.mediaFormat.4", "WMV"),
                FieldDef.of("mediaEvent", "select", "jt808.f.mediaEvent", "事件项编码").def("0")
                        .option("0", "jt808.o.mediaEvent.0", "平台下发指令").option("1", "jt808.o.mediaEvent.1", "定时动作")
                        .option("2", "jt808.o.mediaEvent.2", "抢劫报警触发").option("3", "jt808.o.mediaEvent.3", "碰撞侧翻报警触发")
                        .option("4", "jt808.o.mediaEvent.4", "门开拍照").option("5", "jt808.o.mediaEvent.5", "门关拍照")
                        .option("6", "jt808.o.mediaEvent.6", "车门由开变关，时速从小于 20 公里到超过 20 公里")
                        .option("7", "jt808.o.mediaEvent.7", "定距拍照"),
                FieldDef.of("channel", "number", "jt808.f.channel", "通道 ID").range(0, 255).def(1)};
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
