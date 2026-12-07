package io.github.xiaowuiot.wusim.core.http;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.codec.inspect.ProtocolInspector;
import io.github.xiaowuiot.protocol.codec.inspect.ProtocolInspectors;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;
import io.github.xiaowuiot.wusim.core.WusimCore;
import io.github.xiaowuiot.wusim.core.traffic.Traffic;
import io.github.xiaowuiot.wusim.core.update.UpdateService;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M0 的接口：内核状态、报文构造和解析（直接用协议库的解析器）、检查和安装更新、重启。
 */
final class ApiRoutes {

    record Result(int status, String body) {
        static Result ok(Object o) {
            try {
                return new Result(200, Core.JSON.writeValueAsString(o));
            } catch (Exception e) {
                return error(500, e.getMessage());
            }
        }

        static Result error(int status, String msg) {
            try {
                return new Result(status, Core.JSON.writeValueAsString(Map.of("error", msg == null ? "" : msg)));
            } catch (Exception e) {
                return new Result(status, "{\"error\":\"\"}");
            }
        }
    }

    static final class ApiException extends RuntimeException {
        final int status;

        ApiException(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    private final CoreOptions opt;
    private final CoreServer server;
    private final UpdateService updates;
    private final ProtocolInspectors inspectors = ProtocolInspectors.load();
    private final Instant started = Instant.now();

    ApiRoutes(CoreOptions opt, CoreServer server, UpdateService updates) {
        this.opt = opt;
        this.server = server;
        this.updates = updates;
    }

    Result handle(String method, String path, Map<String, List<String>> params, String body) throws Exception {
        String key = method + " " + path;
        return switch (key) {
            case "GET /api/health" -> Result.ok(health());
            case "GET /api/templates" -> Result.ok(inspector(param(params, "protocol", "jt808")).templates());
            case "POST /api/build" -> Result.ok(build(Core.JSON.readTree(body)));
            case "POST /api/inspect" -> Result.ok(inspect(Core.JSON.readTree(body)));
            case "GET /api/update/check" -> Result.ok(updates.check());
            case "POST /api/update/apply" -> Result.ok(updates.applyAsync());
            case "POST /api/restart" -> Result.ok(exitLater(WusimCore.EXIT_RESTART, "请求重启"));
            case "POST /api/shutdown" -> Result.ok(exitLater(0, "请求退出"));
            case "POST /api/ui-hello" -> Result.ok(uiHello(Core.JSON.readTree(body)));
            case "GET /api/devices" -> Result.ok(server.devices().list());
            case "GET /api/devices/detail" -> Result.ok(server.devices().detail(param(params, "phone", "")));
            case "POST /api/devices/create" -> Result.ok(server.devices().create(Core.JSON.readTree(body)));
            case "POST /api/devices/batch" -> Result.ok(server.devices().batch(Core.JSON.readTree(body)));
            case "POST /api/devices/update" -> Result.ok(server.devices().update(Core.JSON.readTree(body)));
            case "POST /api/devices/online" -> {
                JsonNode n = Core.JSON.readTree(body);
                yield Result.ok(server.devices().online(phones(n), n.path("perSecond").asInt(50)));
            }
            case "POST /api/devices/offline" -> Result.ok(server.devices().offline(phones(Core.JSON.readTree(body))));
            case "POST /api/devices/delete" -> Result.ok(server.devices().delete(phones(Core.JSON.readTree(body))));
            case "GET /api/connection" -> Result.ok(server.devices().connection());
            case "POST /api/connection" -> Result.ok(server.devices().setConnection(Core.JSON.readTree(body)));
            case "GET /api/logs" -> Result.ok(logs(params));
            case "GET /api/logs/detail" -> Result.ok(logDetail(Long.parseLong(param(params, "id", "0"))));
            case "POST /api/logs/clear" -> {
                server.traffic().clear();
                server.trafficStats().clear();
                yield Result.ok(Map.of("ok", true));
            }
            case "GET /api/wb/catalog" -> Result.ok(server.workbench().catalog());
            case "GET /api/wb/schema" -> Result.ok(server.workbench().schema(param(params, "id", "")));
            case "POST /api/wb/build" -> Result.ok(server.workbench().build(Core.JSON.readTree(body)));
            case "POST /api/wb/parse" -> Result.ok(server.workbench().parse(Core.JSON.readTree(body)));
            case "POST /api/wb/send" -> Result.ok(server.workbench().send(Core.JSON.readTree(body)));
            case "POST /api/wb/sendForm" -> Result.ok(server.workbench().sendForm(Core.JSON.readTree(body)));
            case "GET /api/settings" -> Result.ok(server.prefs().settings());
            case "POST /api/settings" -> Result.ok(server.prefs().update(Core.JSON.readTree(body)));
            case "GET /api/favorites" -> Result.ok(server.prefs().favorites());
            case "POST /api/favorites/add" -> Result.ok(server.prefs().addFavorite(Core.JSON.readTree(body)));
            case "POST /api/favorites/delete" -> Result.ok(server.prefs().deleteFavorite(Core.JSON.readTree(body).path("id").asText()));
            case "POST /api/devices/import" -> Result.ok(server.devices().importCsv(Core.JSON.readTree(body).path("csv").asText("")));
            case "GET /api/logs/stats" -> Result.ok(server.trafficStats().view());
            case "GET /api/replies" -> Result.ok(server.replyRules().view());
            case "POST /api/replies" -> Result.ok(server.replyRules().update(Core.JSON.readTree(body)));
            case "POST /api/replies/upgrade" -> Result.ok(server.replyRules().setUpgradeResult(Core.JSON.readTree(body).path("result").asInt()));
            case "POST /api/replies/reset" -> Result.ok(server.replyRules().reset());
            case "GET /api/tasks" -> Result.ok(server.tasks().list());
            case "POST /api/tasks/save" -> Result.ok(server.tasks().save(Core.JSON.readTree(body)));
            case "POST /api/tasks/delete" -> Result.ok(server.tasks().delete(Core.JSON.readTree(body).path("id").asText()));
            case "POST /api/tasks/start" -> Result.ok(server.tasks().start(Core.JSON.readTree(body).path("id").asText()));
            case "POST /api/tasks/stop" -> Result.ok(server.tasks().stop(Core.JSON.readTree(body).path("id").asText()));
            case "POST /api/devices/faults" -> Result.ok(server.devices().setFaults(Core.JSON.readTree(body)));
            case "GET /api/scenarios" -> Result.ok(java.util.Arrays.stream(io.github.xiaowuiot.wusim.engine.fault.Fault.values())
                    .map(f -> Map.of("id", f.cliName(), "name", f.label())).toList());
            case "GET /api/gb/templates" -> Result.ok(io.github.xiaowuiot.wusim.core.gb.SipText.templates());
            case "POST /api/gb/parse" -> Result.ok(io.github.xiaowuiot.wusim.core.gb.SipText.parse(
                    io.github.xiaowuiot.wusim.core.gb.SipText.normalize(Core.JSON.readTree(body).path("text").asText(""))));
            case "POST /api/gb/send" -> Result.ok(gbSend(Core.JSON.readTree(body)));
            case "POST /api/gb/hangup" -> {
                var n = Core.JSON.readTree(body);
                yield Result.ok(server.devices().hangup(n.path("phone").asText(), n.path("callId").asText()));
            }
            default -> Result.error(404, "没有这个接口：" + key);
        };
    }

    /** 报文工作台发 SIP：按每台设备替换变量，换行和 Content-Length 自动修正 */
    private Map<String, Object> gbSend(com.fasterxml.jackson.databind.JsonNode req) {
        List<String> phones = new ArrayList<>();
        req.path("phones").forEach(p -> phones.add(p.asText()));
        if (phones.isEmpty()) {
            throw new IllegalArgumentException("先选要发送的设备");
        }
        String text = req.path("text").asText("");
        if (text.isBlank()) {
            throw new IllegalArgumentException("没有可发送的报文");
        }
        List<String> offline = new ArrayList<>();
        for (String p : phones) {
            Map<String, String> vars = new LinkedHashMap<>(server.devices().variables(p));
            vars.put("branch", io.github.xiaowuiot.protocol.gb28181.sip.SipIds.branch());
            vars.put("tag", io.github.xiaowuiot.protocol.gb28181.sip.SipIds.tag());
            vars.put("callId", io.github.xiaowuiot.protocol.gb28181.sip.SipIds.callId(vars.getOrDefault("localIp", "127.0.0.1")));
            String filled = io.github.xiaowuiot.wusim.core.gb.SipText.fill(text, vars);
            byte[] wire = io.github.xiaowuiot.wusim.core.gb.SipText.normalize(filled);
            if (!server.devices().sendWire(List.of(p), wire).getOrDefault(p, false)) {
                offline.add(p);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("devices", phones.size() - offline.size());
        m.put("offline", offline);
        return m;
    }

    private Map<String, Object> health() {
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "Wusim");
        m.put("version", Core.VERSION);
        m.put("edition", opt.edition);
        m.put("shell", opt.shell);
        m.put("java", System.getProperty("java.version") + " (" + System.getProperty("java.vm.name") + ")");
        m.put("os", System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        m.put("pid", ProcessHandle.current().pid());
        m.put("uptimeMs", Duration.between(started, Instant.now()).toMillis());
        m.put("startupMs", WusimCore.startupMs);
        m.put("heapUsedMB", (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024);
        m.put("heapMaxMB", rt.maxMemory() / 1024 / 1024);
        m.put("baseDir", opt.baseDir == null ? null : opt.baseDir.toString());
        m.put("dataDir", opt.dataDir.toString());
        m.put("protocols", inspectors.all().stream()
                .map(i -> Map.of("id", i.id(), "name", i.name(), "standard", i.standard()))
                .toList());
        return m;
    }

    private ProtocolInspector inspector(String id) {
        ProtocolInspector i = inspectors.get(id);
        if (i == null) {
            throw new ApiException(400, "不支持的协议：" + id);
        }
        return i;
    }

    private Map<String, Object> build(JsonNode req) {
        ProtocolInspector i = inspector(req.path("protocol").asText("jt808"));
        String msgId = req.path("messageId").asText();
        Map<String, String> values = new LinkedHashMap<>();
        req.path("values").fields().forEachRemaining(e -> values.put(e.getKey(), e.getValue().asText()));
        byte[] bytes;
        try {
            bytes = i.build(msgId, values);
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            throw new ApiException(400, e.getMessage());
        }
        return Map.of("hex", HexFormat.ofDelimiter(" ").withUpperCase().formatHex(bytes), "length", bytes.length);
    }

    private Map<String, Object> inspect(JsonNode req) {
        byte[] data;
        try {
            data = ProtocolInspectors.parseHex(req.path("hex").asText());
        } catch (RuntimeException e) {
            throw new ApiException(400, "十六进制格式不对：" + e.getMessage());
        }
        String protocol = req.path("protocol").asText("");
        if (protocol.isEmpty()) {
            List<ProtocolInspectors.Candidate> c = inspectors.detect(data);
            if (c.isEmpty()) {
                throw new ApiException(422, "认不出是什么协议");
            }
            protocol = c.get(0).getId();
        }
        List<Frame> frames = inspector(protocol).inspect(data);
        return Map.of("protocol", protocol, "frames", frames);
    }

    private Map<String, Object> exitLater(int code, String why) {
        Core.log(why + "，退出码 " + code);
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            System.exit(code);
        }, "exit");
        t.setDaemon(true);
        t.start();
        return Map.of("ok", true);
    }

    private Map<String, Object> uiHello(JsonNode req) {
        // CI 冒烟测试靠这一行判断窗口真的把界面加载出来了
        Core.log("UI_CONNECTED shell=" + req.path("shell").asText("?") + " loadMs=" + req.path("loadMs").asText("?")
                + " ua=" + req.path("userAgent").asText(""));
        return Map.of("ok", true, "clients", server.clientCount());
    }

    /** {phones: [...]}，空或没有表示全部 */
    private static List<String> phones(JsonNode req) {
        List<String> list = new java.util.ArrayList<>();
        req.path("phones").forEach(p -> list.add(p.asText()));
        return list;
    }

    /**
     * 收发日志：从新到旧取最多 limit 条（默认 1000），可按设备、方向、关键字（消息 ID、终端号、十六进制片段）、只看问题筛选
     */
    private Map<String, Object> logs(Map<String, List<String>> params) {
        String phone = param(params, "phone", "");
        String dir = param(params, "dir", "");
        String q = param(params, "q", "").trim().toUpperCase().replace("0X", "").replace(" ", "");
        boolean problems = Boolean.parseBoolean(param(params, "problems", "false"));
        int limit = Math.max(1, Math.min(5000, Integer.parseInt(param(params, "limit", "1000"))));
        List<Traffic.Entry> items = server.traffic().query(e -> (phone.isEmpty() || phone.equals(e.phone))
                && (dir.isEmpty() || dir.equals(e.dir))
                && (!problems || e.problem())
                && (q.isEmpty() || e.msgId.toUpperCase().contains(q) || e.phone.contains(q)
                || e.name.toUpperCase().contains(q) || e.hex().replace(" ", "").contains(q)), limit);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", items);
        m.put("total", server.traffic().size());
        return m;
    }

    private Map<String, Object> logDetail(long id) {
        Traffic.Entry e = server.traffic().get(id)
                .orElseThrow(() -> new ApiException(404, "这条日志已经不在缓冲里了"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entry", e);
        m.put("hex", e.hex());
        if ("gb28181".equals(e.protocol)) {
            m.put("text", io.github.xiaowuiot.wusim.core.gb.SipText.text(e.wire()));
            try {
                m.put("sip", io.github.xiaowuiot.wusim.core.gb.SipText.parse(e.wire()));
            } catch (IllegalArgumentException ex) {
                m.put("sipError", ex.getMessage());
            }
            return m;
        }
        List<Frame> frames = inspector(e.protocol).inspect(e.wire());
        m.put("frame", frames.isEmpty() ? null : frames.get(0));
        return m;
    }

    private static String param(Map<String, List<String>> p, String k, String def) {
        List<String> v = p.get(k);
        return v == null || v.isEmpty() ? def : v.get(0);
    }
}
