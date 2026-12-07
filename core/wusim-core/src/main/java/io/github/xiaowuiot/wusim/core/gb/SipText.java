package io.github.xiaowuiot.wusim.core.gb;

import io.github.xiaowuiot.protocol.gb28181.manscdp.ManscdpXml;
import io.github.xiaowuiot.protocol.gb28181.manscdp.XmlNode;
import io.github.xiaowuiot.protocol.gb28181.sip.SipCodec;
import io.github.xiaowuiot.protocol.gb28181.sip.SipMessage;
import io.github.xiaowuiot.protocol.gb28181.sip.SipRequest;
import io.github.xiaowuiot.protocol.gb28181.sip.SipResponse;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GB/T 28181 的 SIP 报文在界面上的样子：收发日志里的一行摘要、详情里的起始行 / 头 / MANSCDP 字段树，以及报文工作台的模板
 */
public final class SipText {

    private static final List<String> METHODS = List.of("REGISTER", "MESSAGE", "INVITE", "ACK", "BYE", "CANCEL",
            "SUBSCRIBE", "NOTIFY", "INFO", "OPTIONS", "UPDATE", "PRACK", "REFER");
    private static final Pattern CMD_TYPE = Pattern.compile("<CmdType>\\s*([A-Za-z]+)\\s*</CmdType>");
    private static final Pattern ROOT = Pattern.compile("<(Query|Control|Response|Notify)>");

    private SipText() {
    }

    /** 收发日志里一行的摘要 */
    public record Summary(String msgId, String name, String cseq) {
    }

    /** 看起来是不是 SIP（以 SIP/2.0 或某个方法名开头） */
    public static boolean isSip(byte[] wire) {
        if (wire.length < 8) {
            return false;
        }
        int n = Math.min(wire.length, 12);
        String head = new String(wire, 0, n, StandardCharsets.ISO_8859_1);
        if (head.startsWith("SIP/2.0 ")) {
            return true;
        }
        for (String m : METHODS) {
            if (head.startsWith(m + " ")) {
                return true;
            }
        }
        return false;
    }

    public static String text(byte[] wire) {
        return new String(wire, charset(wire));
    }

    /** 请求：msgId 是方法名，name 是 MANSCDP 的 Query/Catalog 这类；应答：msgId 是状态码，name 是 原因 + 对应的方法 */
    public static Summary summarize(byte[] wire) {
        String t = text(wire);
        int eol = t.indexOf("\r\n");
        String first = eol < 0 ? t : t.substring(0, eol);
        String cseq = header(t, "CSeq");
        Matcher cm = CMD_TYPE.matcher(t);
        Matcher rm = ROOT.matcher(t);
        String cmd = cm.find() ? (rm.find() ? rm.group(1) + "/" : "") + cm.group(1) : null;
        if (first.startsWith("SIP/2.0 ")) {
            String[] p = first.split(" ", 3);
            String method = cseq == null ? "" : cseq.replaceAll("^\\s*\\d+\\s*", "");
            return new Summary(p.length > 1 ? p[1] : "?", (p.length > 2 ? p[2] : "") + (method.isEmpty() ? "" : " · " + method), cseq);
        }
        String method = first.split(" ", 2)[0];
        String name = cmd != null ? cmd : method.equals("REGISTER") ? registerName(t) : "";
        return new Summary(method, name, cseq);
    }

    private static String registerName(String t) {
        String exp = header(t, "Expires");
        String auth = header(t, "Authorization");
        if ("0".equals(exp == null ? null : exp.trim())) {
            return "注销";
        }
        return auth == null ? "注册" : "注册（带认证）";
    }

    private static String header(String t, String name) {
        Matcher m = Pattern.compile("(?im)^" + Pattern.quote(name) + "\\s*:\\s*(.*)$").matcher(t);
        return m.find() ? m.group(1).trim() : null;
    }

    /**
     * 拆开一条 SIP 报文：起始行、头（按顺序）、正文；MANSCDP 正文再拆成字段树，SDP 拆成行
     */
    public static Map<String, Object> parse(byte[] wire) {
        SipMessage m;
        try {
            m = SipCodec.parse(wire);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("不是合法的 SIP 报文：" + e.getMessage());
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("startLine", m.startLine());
        r.put("kind", m.isRequest() ? "request" : "response");
        r.put("method", m.isRequest() ? ((SipRequest) m).method() : (m.cseq() == null ? "" : m.cseq().method()));
        if (!m.isRequest()) {
            r.put("status", ((SipResponse) m).status());
        }
        List<List<String>> headers = new ArrayList<>();
        for (String[] h : m.allHeaders()) {
            headers.add(List.of(h[0], h[1]));
        }
        r.put("headers", headers);
        if (m.hasBody()) {
            String ct = m.contentType() == null ? "" : m.contentType().toLowerCase(Locale.ROOT);
            byte[] body = m.body();
            if (ct.contains("manscdp") || ct.contains("xml")) {
                r.put("bodyType", "manscdp");
                r.put("body", ManscdpXml.decodeText(body));
                try {
                    r.put("tree", tree(ManscdpXml.parse(body)));
                } catch (RuntimeException e) {
                    r.put("treeError", e.getMessage());
                }
            } else if (ct.contains("sdp")) {
                r.put("bodyType", "sdp");
                r.put("body", new String(body, StandardCharsets.UTF_8));
            } else {
                r.put("bodyType", "text");
                r.put("body", new String(body, StandardCharsets.UTF_8));
            }
        }
        return r;
    }

    /** 文本框里粘进来的报文：换行统一成 CRLF，Content-Length 按实际正文重算（手工改过正文也能发） */
    public static byte[] normalize(String text) {
        String t = text.replace("\r\n", "\n").replace("\n", "\r\n");
        byte[] wire = t.getBytes(StandardCharsets.ISO_8859_1);
        int split = t.indexOf("\r\n\r\n");
        String head = split < 0 ? t.stripTrailing() : t.substring(0, split);
        String body = split < 0 ? "" : t.substring(split + 4);
        // 正文按 XML 声明的字符集编回去（GB2312 用 GB18030，中文通道名才不会乱）
        byte[] b = body.getBytes(charset(wire));
        StringBuilder sb = new StringBuilder();
        boolean hasLength = false;
        for (String line : head.split("\r\n")) {
            if (line.isBlank()) {
                continue;
            }
            if (line.toLowerCase(Locale.ROOT).matches("^(content-length|l)\\s*:.*")) {
                sb.append("Content-Length: ").append(b.length).append("\r\n");
                hasLength = true;
            } else {
                sb.append(line).append("\r\n");
            }
        }
        if (!hasLength) {
            sb.append("Content-Length: ").append(b.length).append("\r\n");
        }
        sb.append("\r\n");
        byte[] h = sb.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[h.length + b.length];
        System.arraycopy(h, 0, out, 0, h.length);
        System.arraycopy(b, 0, out, h.length, b.length);
        return out;
    }

    private static Map<String, Object> tree(XmlNode n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", n.name());
        if (!n.attributes().isEmpty()) {
            m.put("attrs", n.attributes());
        }
        if (n.children().isEmpty()) {
            m.put("value", n.text());
        } else {
            List<Map<String, Object>> kids = new ArrayList<>();
            for (XmlNode c : n.children()) {
                kids.add(tree(c));
            }
            m.put("children", kids);
        }
        return m;
    }

    private static Charset charset(byte[] wire) {
        String head = new String(wire, 0, Math.min(wire.length, 4096), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        return head.contains("encoding=\"gb") ? ManscdpXml.GB18030 : StandardCharsets.UTF_8;
    }

    private static final Pattern VAR = Pattern.compile("\\$\\{([A-Za-z0-9_]+)}");

    /** 替换 ${变量}，不认识的保持原样 */
    public static String fill(String text, Map<String, String> vars) {
        Matcher m = VAR.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String r = vars.get(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(r != null ? r : m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 报文工作台的模板：${变量} 发送时按每台设备替换，${branch}、${tag}、${callId} 每次新生成 */
    public static List<Map<String, String>> templates() {
        List<Map<String, String>> list = new ArrayList<>();
        String via = "Via: SIP/2.0/${transport} ${localIp}:${localPort};rport;branch=${branch}\r\n";
        String from = "From: <sip:${deviceId}@${domain}>;tag=${tag}\r\n";
        String toPlatform = "To: <sip:${platformId}@${domain}>\r\n";
        list.add(template("register", "REGISTER",
                "REGISTER sip:${platformId}@${domain} SIP/2.0\r\n" + via + from
                        + "To: <sip:${deviceId}@${domain}>\r\n"
                        + "Call-ID: ${callId}\r\n"
                        + "CSeq: 1 REGISTER\r\n"
                        + "Contact: <sip:${deviceId}@${localIp}:${localPort}>\r\n"
                        + "Max-Forwards: 70\r\n"
                        + "User-Agent: Wusim\r\n"
                        + "Expires: 3600\r\n"
                        + "Content-Length: 0\r\n\r\n"));
        list.add(template("keepalive", "MESSAGE · Keepalive", message(via, from, toPlatform,
                "<Notify>\r\n<CmdType>Keepalive</CmdType>\r\n<SN>${sn}</SN>\r\n<DeviceID>${deviceId}</DeviceID>\r\n"
                        + "<Status>OK</Status>\r\n</Notify>\r\n")));
        list.add(template("catalog", "MESSAGE · Response/Catalog", message(via, from, toPlatform,
                "<Response>\r\n<CmdType>Catalog</CmdType>\r\n<SN>${sn}</SN>\r\n<DeviceID>${deviceId}</DeviceID>\r\n"
                        + "<SumNum>1</SumNum>\r\n<DeviceList Num=\"1\">\r\n<Item>\r\n<DeviceID>${channelId}</DeviceID>\r\n"
                        + "<Name>Camera</Name>\r\n<Manufacturer>Wusim</Manufacturer>\r\n<Model>Wusim-IPC</Model>\r\n"
                        + "<Owner>Owner</Owner>\r\n<CivilCode>340200</CivilCode>\r\n<Address>Address</Address>\r\n"
                        + "<Parental>0</Parental>\r\n<ParentID>${deviceId}</ParentID>\r\n<SafetyWay>0</SafetyWay>\r\n"
                        + "<RegisterWay>1</RegisterWay>\r\n<Secrecy>0</Secrecy>\r\n<Status>ON</Status>\r\n"
                        + "<Longitude>${lng}</Longitude>\r\n<Latitude>${lat}</Latitude>\r\n"
                        + "<Info>\r\n<PTZType>1</PTZType>\r\n</Info>\r\n</Item>\r\n</DeviceList>\r\n</Response>\r\n")));
        list.add(template("position", "MESSAGE · Notify/MobilePosition", message(via, from, toPlatform,
                "<Notify>\r\n<CmdType>MobilePosition</CmdType>\r\n<SN>${sn}</SN>\r\n<DeviceID>${deviceId}</DeviceID>\r\n"
                        + "<Time>${time}</Time>\r\n<Longitude>${lng}</Longitude>\r\n<Latitude>${lat}</Latitude>\r\n"
                        + "<Speed>${speed}</Speed>\r\n<Direction>${direction}</Direction>\r\n<Altitude>0</Altitude>\r\n"
                        + "</Notify>\r\n")));
        list.add(template("alarm", "MESSAGE · Notify/Alarm", message(via, from, toPlatform,
                "<Notify>\r\n<CmdType>Alarm</CmdType>\r\n<SN>${sn}</SN>\r\n<DeviceID>${channelId}</DeviceID>\r\n"
                        + "<AlarmPriority>1</AlarmPriority>\r\n<AlarmMethod>5</AlarmMethod>\r\n<AlarmTime>${time}</AlarmTime>\r\n"
                        + "<Longitude>${lng}</Longitude>\r\n<Latitude>${lat}</Latitude>\r\n"
                        + "<Info>\r\n<AlarmType>2</AlarmType>\r\n</Info>\r\n</Notify>\r\n")));
        list.add(template("bye", "BYE",
                "BYE sip:${platformId}@${domain} SIP/2.0\r\n" + via
                        + "From: <sip:${channelId}@${domain}>;tag=填设备的 tag\r\n"
                        + "To: <sip:${platformId}@${domain}>;tag=填平台的 tag\r\n"
                        + "Call-ID: 填点播的 Call-ID\r\n"
                        + "CSeq: 2 BYE\r\n"
                        + "Max-Forwards: 70\r\n"
                        + "User-Agent: Wusim\r\n"
                        + "Content-Length: 0\r\n\r\n"));
        return list;
    }

    private static String message(String via, String from, String to, String xml) {
        return "MESSAGE sip:${platformId}@${domain} SIP/2.0\r\n" + via + from + to
                + "Call-ID: ${callId}\r\n"
                + "CSeq: 20 MESSAGE\r\n"
                + "Content-Type: Application/MANSCDP+xml\r\n"
                + "Max-Forwards: 70\r\n"
                + "User-Agent: Wusim\r\n"
                + "Content-Length: 0\r\n\r\n"
                + "<?xml version=\"1.0\" encoding=\"GB2312\"?>\r\n" + xml;
    }

    private static Map<String, String> template(String id, String name, String text) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("text", text);
        return m;
    }
}
