package io.github.xiaowuiot.wusim.core.replies;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.engine.jt808.ReplyPolicy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自动应答规则（data/replies.json）：每条平台指令的处理方式，对所有设备生效，改了马上生效；同时数命中次数。
 */
public final class ReplyRules implements ReplyPolicy {

    /** 一条规则 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Rule {
        /** normal 默认、fail 回失败、error 回消息有误、unsupported 回不支持、ignore 不回、delay 延迟、custom 自定义、disconnect 断开 */
        public String behavior = "normal";
        public long delayMs = 3000;
        public String customId = "0001";
        public String customBody = "{replySerial} {replyId} 00";
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Data {
        public Map<String, Rule> rules = new LinkedHashMap<>();
        /** 升级结果：0 成功、1 失败、2 取消 */
        public int upgradeResult;
    }

    /** 模拟器会处理的平台指令（应答表的行）：消息 ID → 默认行为说明 */
    private static final Map<Integer, String> COMMANDS = new LinkedHashMap<>();

    static {
        String[][] rows = {
                {"8103", "设置终端参数", "参数生效，回成功"},
                {"8104", "查询终端参数", "回 0x0104 全部参数"},
                {"8106", "查询指定终端参数", "回 0x0104 指定参数"},
                {"8107", "查询终端属性", "回 0x0107"},
                {"8105", "终端控制", "回成功；复位、关连接类指令会断开重连"},
                {"8108", "下发终端升级包", "回成功，3 秒后报 0x0108 升级结果"},
                {"8201", "位置信息查询", "回 0x0201 当前位置"},
                {"8202", "临时位置跟踪控制", "回成功，按间隔加报位置"},
                {"8203", "人工确认报警消息", "回成功，清掉确认的报警位"},
                {"8204", "链路检测", "回成功"},
                {"8300", "文本信息下发", "回成功"},
                {"8500", "车辆控制", "回 0x0500，车门状态跟着变"},
                {"8600", "设置圆形区域", "回成功，按区域判断进出报警"},
                {"8602", "设置矩形区域", "同上"},
                {"8604", "设置多边形区域", "同上"},
                {"8606", "设置路线", "同上"},
                {"8601", "删除圆形区域", "回成功"},
                {"8608", "查询区域或线路数据", "回 0x0608"},
                {"8801", "摄像头立即拍摄命令", "回 0x0805，再按 0x0801 分包上传图片"},
                {"8802", "存储多媒体数据检索", "回 0x0802"},
                {"8A00", "平台 RSA 公钥", "回成功"},
                {"9003", "查询终端音视频属性", "回 0x1003"},
                {"9101", "实时音视频传输请求", "回成功，连流媒体服务器推 H.264"},
                {"9102", "音视频实时传输控制", "回成功，停止 / 暂停 / 切码流"},
                {"9205", "查询资源列表", "回 0x1205 录像列表"},
                {"9201", "远程录像回放请求", "回 0x1205 并推流"},
                {"9208", "报警附件上传指令", "回成功，连附件服务器上传图片"}
        };
        for (String[] r : rows) {
            COMMANDS.put(Integer.parseInt(r[0], 16), r[1] + "|" + r[2]);
        }
    }

    private static final ObjectMapper JSON = Core.JSON.copy().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;
    private volatile Data data;
    private final Map<Integer, AtomicLong> hits = new ConcurrentHashMap<>();

    public ReplyRules(Path dataDir) {
        this.file = dataDir.resolve("replies.json");
        Data d = null;
        if (Files.isRegularFile(file)) {
            try {
                d = JSON.readValue(file.toFile(), Data.class);
            } catch (IOException e) {
                Core.log("replies.json 读不出来（" + e.getMessage() + "），用默认规则");
            }
        }
        this.data = d == null ? new Data() : d;
    }

    // ================================================================ 给引擎用

    @Override
    public Reply decide(String phone, int msgId) {
        hits.computeIfAbsent(msgId, k -> new AtomicLong()).incrementAndGet();
        Rule r = data.rules.get(String.format("%04X", msgId));
        if (r == null) {
            return Reply.NORMAL;
        }
        return switch (r.behavior) {
            case "fail" -> Reply.result(1);
            case "error" -> Reply.result(2);
            case "unsupported" -> Reply.result(3);
            case "ignore" -> Reply.ignore();
            case "delay" -> Reply.delay(r.delayMs);
            case "custom" -> Reply.custom(Integer.parseInt(r.customId, 16), r.customBody);
            case "disconnect" -> Reply.disconnect();
            default -> Reply.NORMAL;
        };
    }

    @Override
    public int upgradeResult() {
        return data.upgradeResult;
    }

    // ================================================================ 给界面用

    public Map<String, Object> view() {
        List<Map<String, Object>> list = new ArrayList<>();
        Data d = data;
        COMMANDS.forEach((id, desc) -> {
            String key = String.format("%04X", id);
            Rule r = d.rules.getOrDefault(key, new Rule());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("msgId", "0x" + key);
            String[] p = desc.split("\\|");
            m.put("name", p[0]);
            m.put("defaultBehavior", p[1]);
            m.put("behavior", r.behavior);
            m.put("delayMs", r.delayMs);
            m.put("customId", r.customId);
            m.put("customBody", r.customBody);
            m.put("hits", hits.getOrDefault(id, new AtomicLong()).get());
            list.add(m);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("commands", list);
        m.put("upgradeResult", d.upgradeResult);
        return m;
    }

    /** {msgId, behavior, delayMs, customId, customBody} */
    public synchronized Map<String, Object> update(JsonNode req) {
        String key = req.path("msgId").asText("").replaceFirst("(?i)^0x", "").toUpperCase();
        if (!key.matches("[0-9A-F]{4}")) {
            throw new IllegalArgumentException("消息 ID 不对：" + req.path("msgId").asText());
        }
        Rule r = new Rule();
        r.behavior = req.path("behavior").asText("normal");
        if (!List.of("normal", "fail", "error", "unsupported", "ignore", "delay", "custom", "disconnect").contains(r.behavior)) {
            throw new IllegalArgumentException("不认识的应答方式：" + r.behavior);
        }
        r.delayMs = req.path("delayMs").asLong(3000);
        if (r.delayMs < 0 || r.delayMs > 600_000) {
            throw new IllegalArgumentException("延迟要在 0 ~ 600000 毫秒之间");
        }
        r.customId = req.path("customId").asText("0001").replaceFirst("(?i)^0x", "").toUpperCase();
        r.customBody = req.path("customBody").asText("");
        if ("custom".equals(r.behavior)) {
            if (!r.customId.matches("[0-9A-F]{4}")) {
                throw new IllegalArgumentException("自定义应答的消息 ID 要 4 位十六进制");
            }
            String probe = r.customBody.replace("{replySerial}", "0000").replace("{replyId}", "0000").replaceAll("[\\s,]", "");
            if (!probe.matches("([0-9A-Fa-f]{2})*")) {
                throw new IllegalArgumentException("自定义应答的消息体要是十六进制（可以用 {replySerial} {replyId}）");
            }
        }
        Data d = copy();
        if ("normal".equals(r.behavior)) {
            d.rules.remove(key);
        } else {
            d.rules.put(key, r);
        }
        data = d;
        save();
        return view();
    }

    public synchronized Map<String, Object> setUpgradeResult(int result) {
        if (result < 0 || result > 2) {
            throw new IllegalArgumentException("升级结果只能是 0 成功、1 失败、2 取消");
        }
        Data d = copy();
        d.upgradeResult = result;
        data = d;
        save();
        return view();
    }

    /** 全部恢复默认 */
    public synchronized Map<String, Object> reset() {
        data = new Data();
        hits.clear();
        save();
        return view();
    }

    private Data copy() {
        return JSON.convertValue(JSON.valueToTree(data), Data.class);
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("replies.json.tmp");
            JSON.writeValue(tmp.toFile(), data);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Core.log("保存 replies.json 失败：" + e.getMessage());
        }
    }
}
