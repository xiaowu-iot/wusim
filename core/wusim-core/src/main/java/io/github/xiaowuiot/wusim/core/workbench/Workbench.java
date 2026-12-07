package io.github.xiaowuiot.wusim.core.workbench;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.codec.inspect.ProtocolInspectors;
import io.github.xiaowuiot.protocol.jt808.inspect.Jt808Inspector;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.device.DeviceService;
import io.github.xiaowuiot.wusim.schema.MessageDef;
import io.github.xiaowuiot.wusim.schema.Values;
import io.github.xiaowuiot.wusim.schema.jt808.Jt808Forms;
import io.github.xiaowuiot.wusim.schema.jt808.Jt808Schemas;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报文工作台：消息树、表单描述、按表单生成、粘贴解析回填、从设备发送。
 */
public final class Workbench {

    /** 表单描述里很多字段是 null，不输出 */
    private static final ObjectMapper SCHEMA_JSON = Core.JSON.copy().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private static final Pattern VAR = Pattern.compile("\\$\\{(\\w+)}");
    private static final HexFormat SPACED = HexFormat.ofDelimiter(" ").withUpperCase();

    private final Jt808Schemas schemas = new Jt808Schemas();
    private final Jt808Inspector inspector = new Jt808Inspector();
    private final DeviceService devices;
    private final AtomicInteger serial = new AtomicInteger(1);
    private volatile ZoneId zone = ZoneId.of("Asia/Shanghai");

    public Workbench(DeviceService devices) {
        this.devices = devices;
    }

    public Object catalog() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        List<Map<String, String>> groups = new ArrayList<>();
        Jt808Schemas.GROUPS.forEach((k, v) -> groups.add(Map.of("key", k, "i18n", "jt808.g." + k, "name", v)));
        m.put("protocol", "jt808");
        m.put("versions", Jt808Schemas.ALL);
        m.put("groups", groups);
        m.put("messages", schemas.catalog());
        return json(m);
    }

    public Object schema(String id) throws Exception {
        MessageDef d = schemas.get(id);
        if (d == null) {
            throw new IllegalArgumentException("还没有 " + id + " 的表单");
        }
        return json(d);
    }

    /**
     * {id, head: {version, phone, serial}, values, device}：device 是当前设备，值里的 ${authCode} 等变量按它替换；
     * serial 空表示自动递增
     */
    public Map<String, Object> build(JsonNode req) {
        String device = req.path("device").asText("");
        String phone = req.path("head").path("phone").asText("").trim();
        if (phone.isEmpty()) {
            phone = device.isEmpty() ? "13800000001" : device;
        }
        int sn = serialOf(req.path("head"));
        byte[] wire = buildOne(req, device.isEmpty() ? phone : device, phone, sn, false);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hex", SPACED.formatHex(wire));
        m.put("length", wire.length);
        m.put("serial", sn);
        m.put("frame", inspector.inspect(wire).get(0));
        return m;
    }

    /**
     * 按表单发给多台设备，每台各自生成：{id, head: {version, phone, serial}, follow, values, modes, phones}
     * <ul>
     *   <li>follow=true 时消息头里的终端号用每台设备自己的，否则都用 head.phone；</li>
     *   <li>值里的 ${phone}、${authCode}、${lat} 等按每台设备替换；</li>
     *   <li>modes 里是随机、自增的字段（键是字段路径，如 speed、extras.0.value），每台设备、每次发送各取一次。</li>
     * </ul>
     */
    public Map<String, Object> sendForm(JsonNode req) {
        List<String> phones = new ArrayList<>();
        req.path("phones").forEach(p -> phones.add(p.asText()));
        if (phones.isEmpty()) {
            throw new IllegalArgumentException("先选要发送的设备");
        }
        boolean follow = req.path("follow").asBoolean(true);
        int sn = serialOf(req.path("head"));
        List<String> offline = new ArrayList<>();
        String last = null;
        for (String p : phones) {
            String headPhone = follow ? p : req.path("head").path("phone").asText(p).trim();
            byte[] wire = buildOne(req, p, headPhone, sn, true);
            last = SPACED.formatHex(wire);
            if (!devices.sendWire(List.of(p), wire).getOrDefault(p, false)) {
                offline.add(p);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("frames", 1);
        m.put("devices", phones.size() - offline.size());
        m.put("offline", offline);
        m.put("hex", last);
        return m;
    }

    private int serialOf(JsonNode h) {
        return h.path("serial").isNumber() || h.path("serial").asText("").matches("\\d+")
                ? h.path("serial").asInt() : serial.getAndUpdate(x -> x >= 0xFFFF ? 1 : x + 1);
    }

    /**
     * @param device  变量取哪台设备的
     * @param forSend 自增字段只在真正发送时往前走
     */
    private byte[] buildOne(JsonNode req, String device, String phone, int sn, boolean forSend) {
        String id = req.path("id").asText();
        Map<String, Object> values = Core.JSON.convertValue(req.path("values"), new TypeReference<>() {
        });
        Map<String, Object> v = values == null ? new LinkedHashMap<>() : values;
        JsonNode modes = req.path("modes");
        if (modes.isObject()) {
            modes.fields().forEachRemaining(e -> ValueModes.apply(v, e.getKey(), e.getValue(), id + "/" + device, forSend));
        }
        Map<String, String> vars = devices.variables(device);
        vars.putIfAbsent("phone", phone);
        vars.put("seq", String.valueOf(sn));
        vars.put("now", java.time.LocalDateTime.now(zone).withNano(0).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        @SuppressWarnings("unchecked")
        Map<String, Object> resolved = (Map<String, Object>) substitute(v, vars);
        try {
            return Jt808Forms.build(id, new Jt808Forms.Head(req.path("head").path("version").asText("2019"), phone, sn),
                    new Values(resolved), zone);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    /**
     * 粘贴的十六进制（可以多帧）→ 每帧的字段树 + 能回填的表单值
     */
    public Map<String, Object> parse(JsonNode req) {
        byte[] data;
        try {
            data = ProtocolInspectors.parseHex(req.path("hex").asText());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("十六进制格式不对：" + e.getMessage());
        }
        if (data.length == 0) {
            throw new IllegalArgumentException("没有内容");
        }
        if (inspector.detect(data) == 0) {
            throw new IllegalArgumentException("看起来不是 JT/T 808 报文");
        }
        List<Map<String, Object>> frames = new ArrayList<>();
        for (Frame f : inspector.inspect(data)) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("frame", f);
            try {
                Jt808Forms.Parsed p = Jt808Forms.parse(HexFormat.of().parseHex(f.getRawHex()));
                one.put("form", p);
            } catch (RuntimeException e) {
                one.put("formError", e.getMessage());
            }
            frames.add(one);
        }
        return Map.of("frames", frames);
    }

    /**
     * {phones, hex, mode}：mode=raw 原样发，fix 先修正长度和校验再发
     */
    public Map<String, Object> send(JsonNode req) {
        List<String> phones = new ArrayList<>();
        req.path("phones").forEach(p -> phones.add(p.asText()));
        if (phones.isEmpty()) {
            throw new IllegalArgumentException("先选要发送的设备");
        }
        byte[] data = ProtocolInspectors.parseHex(req.path("hex").asText());
        List<byte[]> frames = splitFrames(data);
        if (frames.isEmpty()) {
            throw new IllegalArgumentException("没有可发送的报文");
        }
        String mode = req.path("mode").asText("raw");
        Map<String, Integer> sent = new LinkedHashMap<>();
        for (String p : phones) {
            sent.put(p, 0);
        }
        for (byte[] f : frames) {
            if ("retarget".equals(mode)) {
                // 每台设备换成自己的终端号和一个新流水号
                for (String p : phones) {
                    byte[] out = Jt808Forms.retarget(f, p, serial.getAndUpdate(x -> x >= 0xFFFF ? 1 : x + 1));
                    devices.sendWire(List.of(p), out).forEach((x, ok) -> sent.merge(x, ok ? 1 : 0, Integer::sum));
                }
                continue;
            }
            byte[] out = "fix".equals(mode) ? Jt808Forms.fix(f) : f;
            devices.sendWire(phones, out).forEach((p, ok) -> sent.merge(p, ok ? 1 : 0, Integer::sum));
        }
        List<String> failed = sent.entrySet().stream().filter(e -> e.getValue() == 0).map(Map.Entry::getKey).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("frames", frames.size());
        m.put("devices", phones.size() - failed.size());
        m.put("offline", failed);
        return m;
    }

    public void zone(ZoneId z) {
        this.zone = z;
    }

    /** 按 7E 切帧（保留 7E）；没有 7E 时整段当一帧并补上 7E */
    static List<byte[]> splitFrames(byte[] data) {
        List<byte[]> list = new ArrayList<>();
        int start = -1;
        for (int i = 0; i < data.length; i++) {
            if ((data[i] & 0xFF) == 0x7E) {
                if (start >= 0 && i - start > 1) {
                    byte[] f = new byte[i - start + 1];
                    System.arraycopy(data, start, f, 0, f.length);
                    list.add(f);
                    start = -1;
                } else {
                    start = i;
                }
            }
        }
        if (list.isEmpty() && data.length > 0 && start < 0) {
            byte[] f = new byte[data.length + 2];
            f[0] = 0x7E;
            System.arraycopy(data, 0, f, 1, data.length);
            f[f.length - 1] = 0x7E;
            list.add(f);
        }
        return list;
    }

    /** 递归替换字符串里的 ${变量}；不认识的变量保持原样 */
    static Object substitute(Object v, Map<String, String> vars) {
        if (v instanceof String s && s.contains("${")) {
            Matcher m = VAR.matcher(s);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String r = vars.get(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(r != null ? r : m.group()));
            }
            m.appendTail(sb);
            return sb.toString();
        }
        if (v instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, x) -> out.put(String.valueOf(k), substitute(x, vars)));
            return out;
        }
        if (v instanceof List<?> list) {
            return list.stream().map(x -> substitute(x, vars)).toList();
        }
        return v;
    }

    private static Object json(Object o) throws Exception {
        // 先按 NON_NULL 序列化再读回树，交给通用的 JSON 输出
        return SCHEMA_JSON.readTree(SCHEMA_JSON.writeValueAsString(o));
    }
}
