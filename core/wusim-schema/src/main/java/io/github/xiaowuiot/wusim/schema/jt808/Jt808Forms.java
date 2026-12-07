package io.github.xiaowuiot.wusim.schema.jt808;

import io.github.xiaowuiot.protocol.codec.util.ByteBufUtils;
import io.github.xiaowuiot.protocol.codec.util.Checksums;
import io.github.xiaowuiot.protocol.jt808.Jt808Header;
import io.github.xiaowuiot.protocol.jt808.Jt808Message;
import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.protocol.jt808.body.Auth;
import io.github.xiaowuiot.protocol.jt808.body.CanBusData;
import io.github.xiaowuiot.protocol.jt808.body.DriverInfo;
import io.github.xiaowuiot.protocol.jt808.body.InfoBodies;
import io.github.xiaowuiot.protocol.jt808.body.LinkBodies;
import io.github.xiaowuiot.protocol.jt808.body.Multimedia;
import io.github.xiaowuiot.protocol.jt808.body.RsaPublicKey;
import io.github.xiaowuiot.protocol.jt808.body.SimpleBodies;
import io.github.xiaowuiot.protocol.jt808.body.TerminalAttributes;
import io.github.xiaowuiot.protocol.jt808.body.GeneralResponse;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.body.LocationBatch;
import io.github.xiaowuiot.protocol.jt808.body.LocationQueryResponse;
import io.github.xiaowuiot.protocol.jt808.body.PassThrough;
import io.github.xiaowuiot.protocol.jt808.body.Register;
import io.github.xiaowuiot.protocol.jt808.body.UpgradeResult;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808Codecs;
import io.github.xiaowuiot.protocol.jt808.codec.Jt808MessageEncoder;
import io.github.xiaowuiot.wusim.schema.Values;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表单值 ↔ 808 报文。
 * <ul>
 *   <li>生成：表单值 → 协议库的消息体类 → {@link Jt808MessageEncoder}（消息头、长度、校验）→ 转义加 7E。和平台端用的是同一份编码实现；</li>
 *   <li>解析回填：报文 → 消息头 + 消息体 → 表单值（位置和附加信息按字节自己读，保证每一项的长度和顺序能原样回填）。</li>
 * </ul>
 */
public final class Jt808Forms {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final HexFormat HEX = HexFormat.of().withUpperCase();

    private Jt808Forms() {
    }

    /** 消息头 */
    public record Head(String version, String phone, int serial) {
    }

    /**
     * 解析回填的结果
     *
     * @param messageId 表单对应的消息（没有表单的消息回填成 custom：消息 ID + 消息体十六进制）
     * @param values    表单值
     * @param problem   回填不了的原因（比如消息体和标准对不上），这时 values 是 custom 的
     */
    public record Parsed(String messageId, String realId, Head head, Map<String, Object> values, String problem) {
    }

    // ================================================================ 生成

    /**
     * @param zone 时间字段空着时用这个时区的「现在」
     * @return 转义后、带首尾 7E 的整帧
     */
    public static byte[] build(String messageId, Head head, Values v, ZoneId zone) {
        String id = Jt808Schemas.normalize(messageId);
        Jt808Version version = version(head.version());
        int msgId;
        Object body;
        if (Jt808Schemas.CUSTOM.equals(id)) {
            byte[] mid = v.hex("msgId");
            if (mid.length != 2) {
                throw new IllegalArgumentException("msgId：消息 ID 要 2 字节");
            }
            msgId = (mid[0] & 0xFF) << 8 | mid[1] & 0xFF;
            List<Values> rows = v.list("rows");
            body = rows.isEmpty() ? v.hex("body") : rows(rows);
        } else {
            msgId = Integer.parseInt(id.substring(2), 16);
            body = body(msgId, v, version, zone);
        }
        if (head.phone() == null || !head.phone().matches("\\d{1,20}")) {
            throw new IllegalArgumentException("phone：终端号只能是数字");
        }
        if (version != Jt808Version.V2019 && head.phone().length() > 12) {
            throw new IllegalArgumentException("phone：2011 / 2013 版终端号最多 12 位");
        }
        Jt808Header h = Jt808Header.of(version, head.phone(), msgId, head.serial() & 0xFFFF);
        ByteBuf plain = Unpooled.buffer();
        Jt808MessageEncoder.encode(new Jt808Message(h, body), plain);
        return wrap(plain);
    }

    private static Object body(int id, Values v, Jt808Version version, ZoneId zone) {
        switch (id) {
            case 0x0001:
                byte[] rid = v.hex("replyId");
                if (rid.length != 2) {
                    throw new IllegalArgumentException("replyId：应答 ID 要 2 字节");
                }
                return new GeneralResponse((int) v.num("replySerial", 0, 0, 65535), (rid[0] & 0xFF) << 8 | rid[1] & 0xFF,
                        (int) v.num("result", 0, 0, 255));
            case 0x0002:
            case 0x0003:
            case 0x0004:
                return null;
            case 0x0100:
                return new Register().setProvince((int) v.num("province", 0, 0, 65535)).setCity((int) v.num("city", 0, 0, 65535))
                        .setMakerId(v.str("makerId", "")).setModel(v.str("model", "")).setTerminalId(v.str("terminalId", ""))
                        .setPlateColor((int) v.num("plateColor", 1, 0, 255)).setPlate(v.str("plate", ""));
            case 0x0102:
                return version == Jt808Version.V2019
                        ? new Auth(v.str("authCode", ""), v.str("imei", ""), v.str("softwareVersion", ""))
                        : new Auth(v.str("authCode", ""));
            case 0x0108:
                return new UpgradeResult((int) v.num("upgradeType", 0, 0, 255), (int) v.num("upgradeResult", 0, 0, 255));
            case 0x0200:
                return location(v, zone);
            case 0x0201:
            case 0x0500:
                return new LocationQueryResponse((int) v.num("replySerial", 0, 0, 65535), location(v, zone));
            case 0x0704:
                List<Location> list = new ArrayList<>();
                for (Values item : v.list("items")) {
                    list.add(location(item, zone));
                }
                if (list.isEmpty()) {
                    throw new IllegalArgumentException("items：至少要一条位置");
                }
                return new LocationBatch((int) v.num("batchType", 1, 0, 1), list);
            case 0x0900:
                return new PassThrough((int) v.num("passType", 0xF0, 0, 255), v.hex("content"));
            case 0x0005:
                return new LinkBodies.ResendRequest((int) v.num("originalSerial", 0, 0, 65535), numbers(v, "packetNos", 65535)
                        .stream().map(Long::intValue).toList());
            case 0x0104: {
                ByteBuf b = Unpooled.buffer();
                b.writeShort((int) v.num("replySerial", 0, 0, 65535));
                List<Values> params = v.list("params");
                if (params.size() > 255) {
                    throw new IllegalArgumentException("params：参数项最多 255 个");
                }
                b.writeByte(params.size());
                for (Values p : params) {
                    byte[] pid = p.hex("paramId");
                    if (pid.length != 4) {
                        throw new IllegalArgumentException("paramId：参数 ID 要 4 字节");
                    }
                    byte[] value = typed(p.str("paramType", "dword"), p, 0);
                    if (value.length > 255) {
                        throw new IllegalArgumentException("value：参数值超过 255 字节");
                    }
                    b.writeBytes(pid).writeByte(value.length).writeBytes(value);
                }
                return ByteBufUtil.getBytes(b);
            }
            case 0x0107: {
                String iccid = v.str("iccid", "");
                if (!iccid.matches("\\d{1,20}")) {
                    throw new IllegalArgumentException("iccid：ICCID 只能是 20 位以内的数字");
                }
                return new TerminalAttributes().setTerminalType((int) v.num("terminalType", 0, 0, 65535))
                        .setMakerId(v.str("makerId", "")).setModel(v.str("model", "")).setTerminalId(v.str("terminalId", ""))
                        .setIccid(iccid).setHardwareVersion(v.str("hardwareVersion", "")).setFirmwareVersion(v.str("firmwareVersion", ""))
                        .setGnssAttr((int) v.num("gnssAttr", 0, 0, 255)).setCommAttr((int) v.num("commAttr", 0, 0, 255));
            }
            case 0x0301:
                return new InfoBodies.EventReport((int) v.num("eventId", 0, 0, 255));
            case 0x0302:
                return new InfoBodies.QuestionAnswer((int) v.num("replySerial", 0, 0, 65535), (int) v.num("answerId", 0, 0, 255));
            case 0x0303:
                return new byte[]{(byte) v.num("infoType", 0, 0, 255), (byte) v.num("subscribe", 1, 0, 1)};
            case 0x0700: {
                byte[] cmd = v.hex("command");
                if (cmd.length != 1) {
                    throw new IllegalArgumentException("command：命令字要 1 字节");
                }
                ByteBuf b = Unpooled.buffer();
                b.writeShort((int) v.num("replySerial", 0, 0, 65535)).writeBytes(cmd).writeBytes(v.hex("data"));
                return ByteBufUtil.getBytes(b);
            }
            case 0x0701:
                return new SimpleBodies.Waybill(v.hex("content"));
            case 0x0702: {
                int status = (int) v.num("cardStatus", 1, 1, 2);
                int read = (int) v.num("readResult", 0, 0, 255);
                java.time.LocalDate valid = null;
                if (status == 1 && read == 0) {
                    try {
                        valid = java.time.LocalDate.parse(v.str("validUntil", "").trim());
                    } catch (DateTimeParseException e) {
                        throw new IllegalArgumentException("validUntil：证件有效期格式应为 yyyy-MM-dd");
                    }
                }
                return new DriverInfo(status, time(v, zone), read, v.str("driverName", ""), v.str("certNo", ""),
                        v.str("authority", ""), valid, v.str("idCard", ""));
            }
            case 0x0705: {
                String rt = v.str("receiveTime", "").trim();
                if (!rt.matches("\\d{1,10}")) {
                    throw new IllegalArgumentException("receiveTime：接收时间是 10 位以内的数字（hhmmss + 4 位毫秒）");
                }
                List<CanBusData.Item> items = new ArrayList<>();
                for (Values c : v.list("canItems")) {
                    byte[] cid = c.hex("canId");
                    byte[] data = c.hex("canData");
                    if (cid.length != 4 || data.length != 8) {
                        throw new IllegalArgumentException("canItems：CAN ID 要 4 字节、数据要 8 字节");
                    }
                    items.add(new CanBusData.Item(Unpooled.wrappedBuffer(cid).readUnsignedInt(), data));
                }
                return new CanBusData(pad(rt, 10), items);
            }
            case 0x0800:
                return new Multimedia.Event(v.num("mediaId", 1), (int) v.num("mediaType", 0, 0, 255),
                        (int) v.num("mediaFormat", 0, 0, 255), (int) v.num("mediaEvent", 0, 0, 255), (int) v.num("channel", 1, 0, 255));
            case 0x0801:
                return new Multimedia.Data(v.num("mediaId", 1), (int) v.num("mediaType", 0, 0, 255),
                        (int) v.num("mediaFormat", 0, 0, 255), (int) v.num("mediaEvent", 0, 0, 255), (int) v.num("channel", 1, 0, 255),
                        location(v, zone), v.hex("mediaData"));
            case 0x0805: {
                int result = (int) v.num("cameraResult", 0, 0, 255);
                return new Multimedia.CameraResponse((int) v.num("replySerial", 0, 0, 65535), result,
                        result == 0 ? numbers(v, "mediaIds", 0xFFFFFFFFL) : List.of());
            }
            case 0x0901: {
                byte[] c = gzip(v.hex("content"));
                ByteBuf b = Unpooled.buffer();
                b.writeInt(c.length).writeBytes(c);
                return ByteBufUtil.getBytes(b);
            }
            case 0x0A00: {
                byte[] n = v.hex("rsaN");
                if (n.length != 128) {
                    throw new IllegalArgumentException("rsaN：RSA 公钥 n 要 128 字节");
                }
                return new RsaPublicKey(v.num("rsaE", 65537), n);
            }
            default:
                throw new IllegalArgumentException(String.format("0x%04X 还没有表单，请用「自定义」按十六进制拼", id));
        }
    }

    /** 时间字段：空表示 zone 时区的「现在」 */
    static LocalDateTime time(Values v, ZoneId zone) {
        String t = v.str("time", "").trim();
        if (t.isEmpty()) {
            return LocalDateTime.now(zone).withNano(0);
        }
        try {
            return LocalDateTime.parse(t, TIME);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("time：时间格式应为 yyyy-MM-dd HH:mm:ss（" + t + "）");
        }
    }

    /** 逗号分隔的数字列表 */
    static List<Long> numbers(Values v, String key, long max) {
        List<Long> out = new ArrayList<>();
        for (String s : v.str(key, "").split("[,，\\s]+")) {
            if (s.isBlank()) {
                continue;
            }
            try {
                long n = Long.parseLong(s.trim());
                if (n < 0 || n > max) {
                    throw new NumberFormatException();
                }
                out.add(n);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(key + "：「" + s + "」不是 0 ~ " + max + " 的数字");
            }
        }
        return out;
    }

    /**
     * 按类型把 value 编成字节：byte / word / dword / bcd / string(GBK) / bytes(十六进制)
     *
     * @param len BCD、STRING 的固定长度，0 表示按内容
     */
    static byte[] typed(String type, Values v, int len) {
        ByteBuf b = Unpooled.buffer();
        switch (type) {
            case "byte" -> b.writeByte((int) v.num("value", 0, 0, 255));
            case "word" -> b.writeShort((int) v.num("value", 0, 0, 65535));
            case "dword" -> b.writeInt((int) v.num("value", 0, 0, 0xFFFFFFFFL));
            case "bcd" -> {
                String d = v.str("value", "").trim();
                if (!d.matches("\\d*")) {
                    throw new IllegalArgumentException("value：BCD 只能是数字（" + d + "）");
                }
                int n = len > 0 ? len : (d.length() + 1) / 2;
                b.writeBytes(HexFormat.of().parseHex(pad(d, n * 2).substring(Math.max(0, pad(d, n * 2).length() - n * 2))));
            }
            case "string" -> {
                byte[] s = v.str("value", "").getBytes(java.nio.charset.Charset.forName("GBK"));
                b.writeBytes(s, 0, len > 0 ? Math.min(len, s.length) : s.length);
                if (len > s.length) {
                    b.writeZero(len - s.length);
                }
            }
            case "bytes" -> b.writeBytes(v.hex("value"));
            default -> throw new IllegalArgumentException("type：不认识的类型 " + type);
        }
        return ByteBufUtil.getBytes(b);
    }

    /** 自定义消息按字段拼 */
    private static byte[] rows(List<Values> rows) {
        ByteBuf b = Unpooled.buffer();
        int i = 1;
        for (Values r : rows) {
            try {
                b.writeBytes(typed(r.str("rowType", "byte"), r, (int) r.num("rowLen", 0, 0, 1023)));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("rows：第 " + i + " 行 " + e.getMessage());
            }
            i++;
        }
        return ByteBufUtil.getBytes(b);
    }

    private static String pad(String s, int width) {
        return s.length() >= width ? s : "0".repeat(width - s.length()) + s;
    }

    static Location location(Values v, ZoneId zone) {
        double lat = v.dbl("lat", 0);
        double lng = v.dbl("lng", 0);
        if (Math.abs(lat) > 90 || Math.abs(lng) > 180) {
            throw new IllegalArgumentException("lat/lng：经纬度超出范围");
        }
        double speed = v.dbl("speed", 0);
        if (speed < 0 || speed > 6553.5) {
            throw new IllegalArgumentException("speed：速度超出范围 0 ~ 6553.5");
        }
        LocalDateTime time = time(v, zone);
        Location l = new Location().setAlarm(v.num("alarm", 0) & 0xFFFFFFFFL).setStatus(v.num("status", 0) & 0xFFFFFFFFL)
                .setLatitude(lat).setLongitude(lng).setAltitude((int) v.num("altitude", 0, 0, 65535)).setSpeed(speed)
                .setDirection((int) v.num("direction", 0, 0, 359)).setTime(time);
        for (Values e : v.list("extras")) {
            byte[][] kv = extra(e);
            int eid = kv[0][0] & 0xFF;
            if (l.getExtras().containsKey(eid)) {
                throw new IllegalArgumentException(String.format("extras：附加信息 0x%02X 重复了", eid));
            }
            l.putExtra(eid, kv[1]);
        }
        return l;
    }

    /** 一项附加信息 → {ID, 内容} */
    private static byte[][] extra(Values e) {
        String id = e.str("id", "");
        ByteBuf b = Unpooled.buffer();
        int eid;
        switch (id.toUpperCase()) {
            case "0X01" -> {
                eid = 0x01;
                b.writeInt((int) Math.round(e.dbl("value", 0) * 10));
            }
            case "0X02" -> {
                eid = 0x02;
                b.writeShort((int) Math.round(e.dbl("value", 0) * 10));
            }
            case "0X03" -> {
                eid = 0x03;
                b.writeShort((int) Math.round(e.dbl("value", 0) * 10));
            }
            case "0X04" -> {
                eid = 0x04;
                b.writeShort((int) e.num("value", 0, 0, 65535));
            }
            case "0X06" -> {
                eid = 0x06;
                long t = e.num("value", 0, -32767, 32767);
                b.writeShort(t < 0 ? 0x8000 | (int) -t : (int) t);
            }
            case "0X11" -> {
                eid = 0x11;
                int type = (int) e.num("posType", 0, 0, 4);
                b.writeByte(type);
                if (type != 0) {
                    b.writeInt((int) e.num("areaId", 0));
                }
            }
            case "0X12" -> {
                eid = 0x12;
                b.writeByte((int) e.num("posType", 1, 0, 4));
                b.writeInt((int) e.num("areaId", 0));
                b.writeByte((int) e.num("inOut", 0, 0, 1));
            }
            case "0X13" -> {
                eid = 0x13;
                b.writeInt((int) e.num("roadId", 0));
                b.writeShort((int) e.num("seconds", 0, 0, 65535));
                b.writeByte((int) e.num("tooLong", 0, 0, 1));
            }
            case "0X25" -> {
                eid = 0x25;
                b.writeInt((int) e.num("value", 0));
            }
            case "0X2A" -> {
                eid = 0x2A;
                b.writeShort((int) e.num("value", 0, 0, 65535));
            }
            case "0X2B" -> {
                eid = 0x2B;
                b.writeInt((int) (e.num("ad1", 0, 0, 65535) << 16 | e.num("ad0", 0, 0, 65535)));
            }
            case "0X30" -> {
                eid = 0x30;
                b.writeByte((int) e.num("value", 0, 0, 255));
            }
            case "0X31" -> {
                eid = 0x31;
                b.writeByte((int) e.num("value", 0, 0, 255));
            }
            case "RAW" -> {
                byte[] rid = e.hex("rawId");
                if (rid.length != 1) {
                    throw new IllegalArgumentException("rawId：附加信息 ID 要 1 字节");
                }
                eid = rid[0] & 0xFF;
                b.writeBytes(e.hex("rawValue"));
            }
            default -> throw new IllegalArgumentException("extras：不认识的附加信息 " + id);
        }
        if (b.readableBytes() > 255) {
            throw new IllegalArgumentException(String.format("extras：附加信息 0x%02X 超过 255 字节", eid));
        }
        return new byte[][]{{(byte) eid}, ByteBufUtil.getBytes(b)};
    }

    // ================================================================ 解析回填

    /**
     * 一帧报文（可以带或不带首尾 7E，转义过的）→ 表单值
     */
    public static Parsed parse(byte[] wire) {
        byte[] u = unescape(strip(wire));
        if (u.length < 13) {
            throw new IllegalArgumentException("报文太短，不是完整的 808 帧");
        }
        ByteBuf all = Unpooled.wrappedBuffer(u, 0, u.length - 1);
        Jt808Header h = Jt808Header.read(all);
        int msgId = h.getMsgId();
        String realId = String.format("0x%04X", msgId);
        ByteBuf body = all.slice();
        byte[] bodyBytes = ByteBufUtil.getBytes(body);
        if (h.isSubpackage()) {
            return custom(h, realId, bodyBytes, "分包消息要等所有包到齐才能按字段回填");
        }
        if (h.getEncryption() != 0) {
            return custom(h, realId, bodyBytes, "消息体加密了，只能按十六进制回填");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            switch (msgId) {
                case 0x0001 -> {
                    GeneralResponse r = GeneralResponse.decode(body, h);
                    m.put("replySerial", r.getReplySerialNo());
                    m.put("replyId", String.format("%04X", r.getReplyMsgId()));
                    m.put("result", String.valueOf(r.getResult()));
                }
                case 0x0002, 0x0003, 0x0004 -> {
                    if (body.isReadable()) {
                        throw new IllegalArgumentException("这条消息应该没有消息体，实际有 " + body.readableBytes() + " 字节");
                    }
                }
                case 0x0100 -> {
                    Register r = Register.decode(body, h);
                    m.put("province", r.getProvince());
                    m.put("city", r.getCity());
                    m.put("makerId", r.getMakerId());
                    m.put("model", r.getModel());
                    m.put("terminalId", r.getTerminalId());
                    m.put("plateColor", String.valueOf(r.getPlateColor()));
                    m.put("plate", r.getPlate());
                }
                case 0x0102 -> {
                    Auth a = Auth.decode(body, h);
                    m.put("authCode", a.getAuthCode());
                    if (h.isV2019()) {
                        m.put("imei", a.getImei());
                        m.put("softwareVersion", a.getSoftwareVersion());
                    }
                }
                case 0x0108 -> {
                    UpgradeResult r = UpgradeResult.decode(body, h);
                    m.put("upgradeType", String.valueOf(r.getType()));
                    m.put("upgradeResult", String.valueOf(r.getResult()));
                }
                case 0x0200 -> readLocation(body, m);
                case 0x0201, 0x0500 -> {
                    m.put("replySerial", body.readUnsignedShort());
                    readLocation(body, m);
                }
                case 0x0704 -> {
                    int count = body.readUnsignedShort();
                    m.put("batchType", String.valueOf(body.readUnsignedByte()));
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (int i = 0; i < count; i++) {
                        int len = body.readUnsignedShort();
                        Map<String, Object> item = new LinkedHashMap<>();
                        readLocation(body.readSlice(len), item);
                        items.add(item);
                    }
                    m.put("items", items);
                }
                case 0x0900 -> {
                    m.put("passType", (int) body.readUnsignedByte());
                    byte[] c = new byte[body.readableBytes()];
                    body.readBytes(c);
                    m.put("content", HEX.formatHex(c));
                }
                case 0x0005 -> {
                    m.put("originalSerial", body.readUnsignedShort());
                    int n = h.isV2019() ? body.readUnsignedShort() : body.readUnsignedByte();
                    List<String> nos = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        nos.add(String.valueOf(body.readUnsignedShort()));
                    }
                    m.put("packetNos", String.join(",", nos));
                }
                case 0x0104 -> {
                    m.put("replySerial", body.readUnsignedShort());
                    int n = body.readUnsignedByte();
                    List<Map<String, Object>> params = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        Map<String, Object> p = new LinkedHashMap<>();
                        p.put("paramId", String.format("%08X", body.readUnsignedInt()));
                        byte[] val = new byte[body.readUnsignedByte()];
                        body.readBytes(val);
                        guessType(val, p);
                        params.add(p);
                    }
                    m.put("params", params);
                }
                case 0x0107 -> {
                    boolean v19 = h.isV2019();
                    m.put("terminalType", body.readUnsignedShort());
                    m.put("makerId", str(body, v19 ? 11 : 5));
                    m.put("model", str(body, v19 ? 30 : 20));
                    m.put("terminalId", str(body, v19 ? 30 : 7));
                    m.put("iccid", bcd(body, 10));
                    m.put("hardwareVersion", byteLenStr(body));
                    m.put("firmwareVersion", byteLenStr(body));
                    m.put("gnssAttr", (int) body.readUnsignedByte());
                    m.put("commAttr", (int) body.readUnsignedByte());
                }
                case 0x0301 -> m.put("eventId", (int) body.readUnsignedByte());
                case 0x0302 -> {
                    m.put("replySerial", body.readUnsignedShort());
                    m.put("answerId", (int) body.readUnsignedByte());
                }
                case 0x0303 -> {
                    m.put("infoType", (int) body.readUnsignedByte());
                    m.put("subscribe", String.valueOf(body.readUnsignedByte()));
                }
                case 0x0700 -> {
                    m.put("replySerial", body.readUnsignedShort());
                    m.put("command", String.format("%02X", body.readUnsignedByte()));
                    m.put("data", HEX.formatHex(rest(body)));
                }
                case 0x0701, 0x0901 -> {
                    int len = body.readInt();
                    if (len < 0 || len != body.readableBytes()) {
                        throw new IllegalArgumentException("内容长度写的是 " + len + "，实际 " + body.readableBytes() + " 字节");
                    }
                    byte[] c = rest(body);
                    m.put("content", HEX.formatHex(msgId == 0x0901 ? gunzip(c) : c));
                }
                case 0x0702 -> {
                    int status = body.readUnsignedByte();
                    m.put("cardStatus", String.valueOf(status));
                    m.put("time", bcdTime(body));
                    if (status == 1) {
                        int read = body.readUnsignedByte();
                        m.put("readResult", String.valueOf(read));
                        if (read == 0) {
                            m.put("driverName", byteLenStr(body));
                            m.put("certNo", str(body, 20));
                            m.put("authority", byteLenStr(body));
                            String d = bcd(body, 4);
                            m.put("validUntil", d.substring(0, 4) + "-" + d.substring(4, 6) + "-" + d.substring(6, 8));
                            if (h.isV2019()) {
                                m.put("idCard", str(body, 20));
                            }
                        }
                    }
                }
                case 0x0705 -> {
                    int n = body.readUnsignedShort();
                    m.put("receiveTime", bcd(body, 5));
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("canId", String.format("%08X", body.readUnsignedInt()));
                        byte[] d = new byte[8];
                        body.readBytes(d);
                        c.put("canData", HEX.formatHex(d));
                        items.add(c);
                    }
                    m.put("canItems", items);
                }
                case 0x0800, 0x0801 -> {
                    m.put("mediaId", body.readUnsignedInt());
                    m.put("mediaType", String.valueOf(body.readUnsignedByte()));
                    m.put("mediaFormat", String.valueOf(body.readUnsignedByte()));
                    m.put("mediaEvent", String.valueOf(body.readUnsignedByte()));
                    m.put("channel", (int) body.readUnsignedByte());
                    if (msgId == 0x0801) {
                        readLocation(body.readSlice(28), m);
                        m.remove("extras");
                        m.put("mediaData", HEX.formatHex(rest(body)));
                    }
                }
                case 0x0805 -> {
                    m.put("replySerial", body.readUnsignedShort());
                    int result = body.readUnsignedByte();
                    m.put("cameraResult", String.valueOf(result));
                    List<String> ids = new ArrayList<>();
                    if (result == 0) {
                        int n = body.readUnsignedShort();
                        for (int i = 0; i < n; i++) {
                            ids.add(String.valueOf(body.readUnsignedInt()));
                        }
                    }
                    m.put("mediaIds", String.join(",", ids));
                }
                case 0x0A00 -> {
                    m.put("rsaE", body.readUnsignedInt());
                    m.put("rsaN", HEX.formatHex(rest(body)));
                }
                default -> {
                    return custom(h, realId, bodyBytes, null);
                }
            }
            if (body.isReadable() && msgId != 0x0100 && msgId != 0x0102) {
                throw new IllegalArgumentException("消息体后面多了 " + body.readableBytes() + " 字节");
            }
        } catch (IndexOutOfBoundsException e) {
            return custom(h, realId, bodyBytes, "消息体比标准规定的短，按十六进制回填");
        } catch (RuntimeException e) {
            return custom(h, realId, bodyBytes, "消息体和标准对不上：" + e.getMessage());
        }
        return new Parsed(realId, realId, head(h), m, null);
    }

    private static Parsed custom(Jt808Header h, String realId, byte[] body, String problem) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("msgId", realId.substring(2));
        m.put("body", HEX.formatHex(body));
        return new Parsed(Jt808Schemas.CUSTOM, realId, head(h), m, problem);
    }

    private static Head head(Jt808Header h) {
        return new Head(String.valueOf(h.getVersion().year()), h.getPhone(), h.getSerialNo());
    }

    static void readLocation(ByteBuf b, Map<String, Object> m) {
        long alarm = b.readUnsignedInt();
        long status = b.readUnsignedInt();
        long lat = b.readUnsignedInt();
        long lng = b.readUnsignedInt();
        m.put("alarm", alarm);
        m.put("status", status);
        m.put("lat", ((status >> 2 & 1) == 1 ? -lat : lat) / 1_000_000.0);
        m.put("lng", ((status >> 3 & 1) == 1 ? -lng : lng) / 1_000_000.0);
        m.put("altitude", b.readUnsignedShort());
        m.put("speed", b.readUnsignedShort() / 10.0);
        m.put("direction", b.readUnsignedShort());
        byte[] t = new byte[6];
        b.readBytes(t);
        String d = HEX.formatHex(t);
        m.put("time", "20" + d.substring(0, 2) + "-" + d.substring(2, 4) + "-" + d.substring(4, 6) + " "
                + d.substring(6, 8) + ":" + d.substring(8, 10) + ":" + d.substring(10, 12));
        List<Map<String, Object>> extras = new ArrayList<>();
        while (b.readableBytes() >= 2) {
            int id = b.readUnsignedByte();
            int len = b.readUnsignedByte();
            if (len > b.readableBytes()) {
                throw new IllegalArgumentException(String.format("附加信息 0x%02X 的长度是 %d，后面只剩 %d 字节", id, len, b.readableBytes()));
            }
            extras.add(readExtra(id, ByteBufUtil.getBytes(b.readSlice(len))));
        }
        if (b.isReadable()) {
            throw new IllegalArgumentException("位置信息最后多了 1 字节");
        }
        m.put("extras", extras);
    }

    private static Map<String, Object> readExtra(int id, byte[] v) {
        Map<String, Object> e = new LinkedHashMap<>();
        ByteBuf b = Unpooled.wrappedBuffer(v);
        int n = v.length;
        String key = String.format("0x%02X", id);
        e.put("id", key);
        switch (id) {
            case 0x01 -> {
                if (n == 4) {
                    e.put("value", b.readUnsignedInt() / 10.0);
                    return e;
                }
            }
            case 0x02, 0x03 -> {
                if (n == 2) {
                    e.put("value", b.readUnsignedShort() / 10.0);
                    return e;
                }
            }
            case 0x04, 0x2A -> {
                if (n == 2) {
                    e.put("value", b.readUnsignedShort());
                    return e;
                }
            }
            case 0x06 -> {
                if (n == 2) {
                    int raw = b.readUnsignedShort();
                    e.put("value", (raw & 0x8000) != 0 ? -(raw & 0x7FFF) : raw);
                    return e;
                }
            }
            case 0x11 -> {
                if (n == 1 || n == 5) {
                    int type = b.readUnsignedByte();
                    e.put("posType", String.valueOf(type));
                    e.put("areaId", n == 5 ? b.readUnsignedInt() : 0L);
                    if (type == 0 == (n == 1)) {
                        return e;
                    }
                }
            }
            case 0x12 -> {
                if (n == 6) {
                    e.put("posType", String.valueOf(b.readUnsignedByte()));
                    e.put("areaId", b.readUnsignedInt());
                    e.put("inOut", String.valueOf(b.readUnsignedByte()));
                    return e;
                }
            }
            case 0x13 -> {
                if (n == 7) {
                    e.put("roadId", b.readUnsignedInt());
                    e.put("seconds", b.readUnsignedShort());
                    e.put("tooLong", String.valueOf(b.readUnsignedByte()));
                    return e;
                }
            }
            case 0x25 -> {
                if (n == 4) {
                    e.put("value", b.readUnsignedInt());
                    return e;
                }
            }
            case 0x2B -> {
                if (n == 4) {
                    long all = b.readUnsignedInt();
                    e.put("ad0", all & 0xFFFF);
                    e.put("ad1", all >> 16);
                    return e;
                }
            }
            case 0x30, 0x31 -> {
                if (n == 1) {
                    e.put("value", (int) b.readUnsignedByte());
                    return e;
                }
            }
            default -> {
            }
        }
        // 不认识的、长度和标准不一样的：按十六进制原样回填
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("id", "raw");
        raw.put("rawId", String.format("%02X", id));
        raw.put("rawValue", HEX.formatHex(v));
        return raw;
    }

    private static final java.nio.charset.Charset GBK = java.nio.charset.Charset.forName("GBK");

    private static String str(ByteBuf b, int len) {
        return ByteBufUtils.readString(b, len, GBK);
    }

    private static String byteLenStr(ByteBuf b) {
        return ByteBufUtils.readByteLengthString(b, GBK);
    }

    private static String bcd(ByteBuf b, int len) {
        byte[] d = new byte[len];
        b.readBytes(d);
        return HEX.formatHex(d);
    }

    private static String bcdTime(ByteBuf b) {
        String d = bcd(b, 6);
        return "20" + d.substring(0, 2) + "-" + d.substring(2, 4) + "-" + d.substring(4, 6) + " "
                + d.substring(6, 8) + ":" + d.substring(8, 10) + ":" + d.substring(10, 12);
    }

    private static byte[] gzip(byte[] data) {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(bo)) {
                z.write(data);
            }
            return bo.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] gunzip(byte[] data) {
        try (java.util.zip.GZIPInputStream z = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
            return z.readAllBytes();
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("GZIP 解压失败：" + e.getMessage());
        }
    }

    private static byte[] rest(ByteBuf b) {
        byte[] r = new byte[b.readableBytes()];
        b.readBytes(r);
        return r;
    }

    /** 参数值没有类型信息：1/2/4 字节当整数，能打印的当文本，其他按十六进制。再生成时字节不变 */
    private static void guessType(byte[] v, Map<String, Object> p) {
        ByteBuf b = Unpooled.wrappedBuffer(v);
        switch (v.length) {
            case 1 -> {
                p.put("paramType", "byte");
                p.put("value", String.valueOf(b.readUnsignedByte()));
            }
            case 2 -> {
                p.put("paramType", "word");
                p.put("value", String.valueOf(b.readUnsignedShort()));
            }
            case 4 -> {
                p.put("paramType", "dword");
                p.put("value", String.valueOf(b.readUnsignedInt()));
            }
            default -> {
                String s = new String(v, GBK);
                boolean text = v.length > 0 && v[v.length - 1] != 0 && s.chars().noneMatch(c -> c < 0x20 || c == 0xFFFD)
                        && java.util.Arrays.equals(s.getBytes(GBK), v);
                p.put("paramType", text ? "string" : "bytes");
                p.put("value", text ? s : HEX.formatHex(v));
            }
        }
    }

    // ================================================================ 换终端号和流水号

    /**
     * 把一帧的终端号、流水号换掉，长度、校验、转义重新算（「换成当前设备的」后发送）。消息体原样保留
     */
    public static byte[] retarget(byte[] wire, String phone, int serial) {
        byte[] u = unescape(strip(wire));
        if (u.length < 13) {
            throw new IllegalArgumentException("报文太短，不是完整的 808 帧");
        }
        ByteBuf all = Unpooled.wrappedBuffer(u, 0, u.length - 1);
        Jt808Header h = Jt808Header.read(all);
        if (phone == null || !phone.matches("\\d{1,20}") || !h.isV2019() && phone.length() > 12) {
            throw new IllegalArgumentException("终端号 " + phone + " 放不进这个版本的消息头");
        }
        h.setPhone(phone);
        h.setSerialNo(serial & 0xFFFF);
        ByteBuf plain = Unpooled.buffer();
        Jt808MessageEncoder.encode(new Jt808Message(h, rest(all)), plain);
        return wrap(plain);
    }

    // ================================================================ 修正

    /**
     * 修正一帧：按实际长度改消息体属性里的长度，重算校验码，重新转义。用于「修正后发送」
     */
    public static byte[] fix(byte[] wire) {
        byte[] u = unescape(strip(wire));
        if (u.length < 13) {
            throw new IllegalArgumentException("报文太短，不是完整的 808 帧");
        }
        ByteBuf b = Unpooled.wrappedBuffer(u).copy(0, u.length - 1);
        int attr = b.getUnsignedShort(2);
        int head = (attr >> 14 & 1) == 1 ? 17 : 12;
        if ((attr >> 13 & 1) == 1) {
            head += 4;
        }
        int bodyLen = b.readableBytes() - head;
        if (bodyLen < 0 || bodyLen > Jt808Header.MAX_BODY_LENGTH) {
            throw new IllegalArgumentException("消息体长度 " + bodyLen + " 不对，没法修正");
        }
        b.setShort(2, attr & ~Jt808Header.MAX_BODY_LENGTH | bodyLen);
        b.writeByte(Checksums.bcc(b, 0, b.readableBytes()));
        return wrap(b);
    }

    /** 未转义的消息（头 + 体 + 校验）→ 转义 + 首尾 7E */
    private static byte[] wrap(ByteBuf plain) {
        ByteBuf out = Unpooled.buffer(plain.readableBytes() + 8);
        out.writeByte(0x7E);
        Jt808Codecs.ESCAPER.escape(plain, out);
        out.writeByte(0x7E);
        return ByteBufUtil.getBytes(out);
    }

    /** 去掉首尾 7E */
    static byte[] strip(byte[] wire) {
        int from = 0;
        int to = wire.length;
        while (from < to && (wire[from] & 0xFF) == 0x7E) {
            from++;
        }
        while (to > from && (wire[to - 1] & 0xFF) == 0x7E) {
            to--;
        }
        byte[] r = new byte[to - from];
        System.arraycopy(wire, from, r, 0, r.length);
        return r;
    }

    /** 7D 02 → 7E，7D 01 → 7D */
    static byte[] unescape(byte[] f) {
        ByteBuf out = Unpooled.buffer(f.length);
        for (int i = 0; i < f.length; i++) {
            int x = f[i] & 0xFF;
            if (x == 0x7D && i + 1 < f.length) {
                int n = f[++i] & 0xFF;
                out.writeByte(n == 0x02 ? 0x7E : n == 0x01 ? 0x7D : n);
            } else {
                out.writeByte(x);
            }
        }
        return ByteBufUtil.getBytes(out);
    }

    private static Jt808Version version(String v) {
        try {
            return Jt808Version.ofYear(Integer.parseInt(v == null || v.isBlank() ? "2019" : v.trim()));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("version：协议版本只能是 2011 / 2013 / 2019");
        }
    }
}
