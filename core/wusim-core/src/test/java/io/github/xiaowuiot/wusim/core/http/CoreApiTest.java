package io.github.xiaowuiot.wusim.core.http;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.xiaowuiot.protocol.jt808.MessageId;
import io.github.xiaowuiot.protocol.jt808.body.Location;
import io.github.xiaowuiot.protocol.jt808.server.InMemoryAuthService;
import io.github.xiaowuiot.protocol.jt808.server.Jt808Server;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内核接口端到端：协议库自带的 808 服务端当平台，走 HTTP 接口批量建设备、上线、看日志、工作台生成并发送、下线、删除
 */
class CoreApiTest {

    @TempDir
    Path dir;

    private Jt808Server platform;
    private CoreServer core;
    private int platformPort;
    private String base;
    private String token;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Location> locations = new CopyOnWriteArrayList<>();
    private final List<String> received = new CopyOnWriteArrayList<>();

    @BeforeEach
    void start() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) {
            platformPort = s.getLocalPort();
        }
        platform = Jt808Server.builder().port(platformPort).bindAddress("127.0.0.1").authService(new InMemoryAuthService())
                .listener((session, msg) -> {
                    received.add(session.getDeviceId() + " " + String.format("0x%04X", msg.getMsgId()));
                    if (msg.getMsgId() == MessageId.LOCATION) {
                        locations.add(msg.getBody());
                    }
                    return CompletableFuture.completedFuture(null);
                }).build();
        platform.start();
        Files.createDirectories(dir.resolve("web"));
        CoreOptions opt = CoreOptions.parse(new String[]{"--data-dir", dir.resolve("data").toString(),
                "--web-dir", dir.resolve("web").toString()});
        token = opt.token;
        core = new CoreServer(opt);
        base = "http://127.0.0.1:" + core.start();
    }

    @AfterEach
    void stop() {
        core.stopSimulation();
        platform.stop();
    }

    @Test
    @Timeout(90)
    void devicesLogsAndWorkbench() throws Exception {
        post("/api/connection", Map.of("host", "127.0.0.1", "port", platformPort, "reportInterval", 1));
        JsonNode b = post("/api/devices/batch", Map.of("count", 3, "startPhone", "013800000001", "plate", "粤B{0001}",
                "versions", List.of("2019", "2013", "2011"), "online", true, "perSecond", 20));
        assertThat(b.path("created").asInt()).isEqualTo(3);
        waitFor(() -> get("/api/devices").path("stats").path("online").asInt() == 3);

        JsonNode list = get("/api/devices");
        assertThat(list.path("devices").get(0).path("phone").asText()).isEqualTo("013800000001");
        assertThat(list.path("devices").get(1).path("plate").asText()).isEqualTo("粤B0002");
        assertThat(list.path("devices").get(2).path("version").asText()).isEqualTo("2011");
        JsonNode detail = get("/api/devices/detail?phone=013800000002");
        assertThat(detail.path("authCode").asText()).isNotBlank();
        assertThat(detail.path("events").toString()).contains("registering", "authenticating", "online");

        // 收发日志：注册、注册应答都有，详情能出字段树
        waitFor(() -> get("/api/logs?phone=013800000001&q=0200").path("items").size() > 0);
        JsonNode logs = get("/api/logs?phone=013800000001");
        assertThat(logs.toString()).contains("0x0100", "0x8100", "0x0102");
        long id = logs.path("items").get(0).path("id").asLong();
        JsonNode d = get("/api/logs/detail?id=" + id);
        assertThat(d.path("frame").path("fields").size()).isGreaterThan(1);

        // 工作台：目录、表单、生成（鉴权码变量替换成设备的）、解析回填、发送
        JsonNode cat = get("/api/wb/catalog");
        assertThat(cat.path("messages").toString()).contains("0x0200", "custom");
        JsonNode schema = get("/api/wb/schema?id=0x0200");
        assertThat(schema.path("fields").toString()).contains("extras", "jt808.alarm.0");
        JsonNode auth = post("/api/wb/build", Map.of("id", "0x0102", "device", "013800000002",
                "head", Map.of("version", "2013", "phone", "013800000002"), "values", Map.of("authCode", "${authCode}")));
        JsonNode parsedAuth = post("/api/wb/parse", Map.of("hex", auth.path("hex").asText()));
        assertThat(parsedAuth.path("frames").get(0).path("form").path("values").path("authCode").asText())
                .isEqualTo(detail.path("authCode").asText());

        JsonNode loc = post("/api/wb/build", Map.of("id", "0x0200", "head", Map.of("version", "2019", "phone", "013800000001"),
                "values", Map.of("lat", 22.5, "lng", 114.1, "speed", 66.6, "alarm", 2, "status", 3, "time", "2026-12-06 08:00:00",
                        "extras", List.of(Map.of("id", "0x01", "value", 99.9)))));
        assertThat(loc.path("frame").path("problems").size()).isZero();
        JsonNode sent = post("/api/wb/send", Map.of("phones", List.of("013800000001"), "hex", loc.path("hex").asText(), "mode", "raw"));
        assertThat(sent.path("devices").asInt()).isEqualTo(1);
        waitFor(() -> locations.stream().anyMatch(l -> l.getSpeed() == 66.6 && l.getAlarm() == 2));

        // 修正后发送：故意改坏校验码
        String hex = loc.path("hex").asText();
        String bad = hex.substring(0, hex.length() - 5) + (hex.charAt(hex.length() - 5) == '0' ? "1" : "0") + hex.substring(hex.length() - 4);
        JsonNode parsedBad = post("/api/wb/parse", Map.of("hex", bad));
        assertThat(parsedBad.path("frames").get(0).path("frame").path("problems").toString()).contains("校验");
        post("/api/wb/send", Map.of("phones", List.of("013800000001"), "hex", bad, "mode", "fix"));
        waitFor(() -> locations.stream().filter(l -> l.getSpeed() == 66.6).count() >= 2);

        // 下线、删除，devices.json 跟着变
        post("/api/devices/offline", Map.of("phones", List.of("013800000003")));
        waitFor(() -> get("/api/devices/detail?phone=013800000003").path("status").asText().equals("idle"));
        post("/api/devices/delete", Map.of("phones", List.of("013800000003")));
        assertThat(get("/api/devices").path("devices").size()).isEqualTo(2);
        String saved = Files.readString(dir.resolve("data").resolve("devices.json"));
        assertThat(saved).contains("013800000001").doesNotContain("013800000003");

        // 参数不对给 400 和原因
        HttpResponse<String> r = raw("POST", "/api/devices/create", Map.of("phone", "1380000000199", "plate", "粤B1", "version", "2013"));
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(r.body()).contains("12 位");
    }

    /**
     * M2：CSV 导入、按表单发给多台（变量、随机、自增各台各自代入）、换终端号发送、收藏、设置、统计、日志写盘
     */
    @Test
    @Timeout(90)
    void perDeviceSendFavoritesSettingsAndStats() throws Exception {
        post("/api/connection", Map.of("host", "127.0.0.1", "port", platformPort, "reportInterval", 60));
        JsonNode imp = post("/api/devices/import", Map.of("csv", "终端号,车牌,版本\n13900000001,粤C0001,2019\n13900000002,粤C0002,2013\n13900000001,重复,2019\n"));
        assertThat(imp.path("imported").asInt()).isEqualTo(2);
        assertThat(imp.path("skipped").toString()).contains("13900000001");
        post("/api/devices/online", Map.of("phones", List.of(), "perSecond", 20));
        waitFor(() -> get("/api/devices").path("stats").path("online").asInt() == 2);

        Map<String, Object> req = Map.of("id", "0x0200", "follow", true, "phones", List.of("13900000001", "13900000002"),
                "head", Map.of("version", "2013"),
                "values", Map.of("lat", "${lat}", "lng", "${lng}", "speed", 0, "direction", 0, "status", 3, "alarm", 0,
                        "time", "${now}", "extras", List.of(Map.of("id", "0x01", "value", 0))),
                "modes", Map.of("speed", Map.of("mode", "random", "min", 80, "max", 90, "scale", 1),
                        "extras.0.value", Map.of("mode", "inc", "start", 100, "step", 10)));
        int before = locations.size();
        JsonNode r1 = post("/api/wb/sendForm", req);
        assertThat(r1.path("devices").asInt()).isEqualTo(2);
        post("/api/wb/sendForm", req);
        waitFor(() -> locations.stream().filter(l -> l.getSpeed() >= 80 && l.getSpeed() <= 90).count() >= 4);
        // 自增：每台设备各自 100、110
        List<Double> miles = locations.subList(before, locations.size()).stream()
                .filter(l -> l.getSpeed() >= 80).map(Location::getMileageKm).toList();
        assertThat(miles).containsExactlyInAnyOrder(100.0, 110.0, 100.0, 110.0);
        assertThat(received).contains("13900000002 0x0200");

        // 换成每台设备自己的终端号后发送
        JsonNode built = post("/api/wb/build", Map.of("id", "0x0002", "head", Map.of("version", "2013", "phone", "13700000000")));
        JsonNode rt = post("/api/wb/send", Map.of("phones", List.of("13900000002"), "hex", built.path("hex").asText(), "mode", "retarget"));
        assertThat(rt.path("devices").asInt()).isEqualTo(1);

        // 收藏
        JsonNode fav = post("/api/favorites/add", Map.of("name", "超速", "msg", "0x0200", "head", Map.of("version", "2013"),
                "values", Map.of("speed", 120), "modes", Map.of()));
        assertThat(get("/api/favorites").toString()).contains("超速");
        post("/api/favorites/delete", Map.of("id", fav.path("id").asText()));
        assertThat(get("/api/favorites").size()).isZero();

        // 设置：时区、日志保留；不认识的时区 400
        JsonNode s = post("/api/settings", Map.of("timeZone", "Asia/Ho_Chi_Minh", "logRetentionDays", 3));
        assertThat(s.path("timeZone").asText()).isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(raw("POST", "/api/settings", Map.of("timeZone", "Mars/Base")).statusCode()).isEqualTo(400);
        assertThat(Files.readString(dir.resolve("data").resolve("settings.json"))).contains("Ho_Chi_Minh");

        // 统计：各消息条数、平台应答耗时
        waitFor(() -> get("/api/logs/stats").path("platformLatency").path("count").asInt() > 0);
        JsonNode st = get("/api/logs/stats");
        assertThat(st.path("messages").toString()).contains("0x0200", "0x8001");
        // 收发日志按天写盘
        waitFor(() -> {
            try (var files = Files.list(dir.resolve("data").resolve("logs"))) {
                return files.anyMatch(f -> f.getFileName().toString().startsWith("traffic-"));
            } catch (Exception e) {
                return false;
            }
        });
    }

    /**
     * M3：应答规则改了马上生效、套用故障场景、32960 车辆、定时任务
     */
    @Test
    @Timeout(90)
    void repliesScenariosGbAndTasks() throws Exception {
        int gbPort;
        try (ServerSocket s = new ServerSocket(0)) {
            gbPort = s.getLocalPort();
        }
        var gb = io.github.xiaowuiot.protocol.gb32960.server.Gb32960Server.builder().port(gbPort).bindAddress("127.0.0.1").build();
        gb.start();
        try {
            post("/api/connection", Map.of("host", "127.0.0.1", "port", platformPort, "reportInterval", 60));
            post("/api/devices/create", Map.of("phone", "13600000001", "plate", "粤D0001", "version", "2013", "online", true));
            JsonNode b = post("/api/devices/batch", Map.of("protocol", "gb32960", "count", 2, "startPhone", "LWSIM000000000001",
                    "plate", "粤D{00001}", "port", gbPort, "reportInterval", 1, "online", true));
            assertThat(b.path("last").asText()).isEqualTo("LWSIM000000000002");
            waitFor(() -> get("/api/devices").path("stats").path("online").asInt() == 3);
            JsonNode gbDev = get("/api/devices/detail?phone=LWSIM000000000002");
            assertThat(gbDev.path("protocol").asText()).isEqualTo("gb32960");
            waitFor(() -> get("/api/devices/detail?phone=LWSIM000000000002").has("soc"));
            // 32960 的收发也进日志，详情用 32960 的解析器
            waitFor(() -> get("/api/logs?phone=LWSIM000000000001&q=0x02").path("items").size() > 0);
            JsonNode gl = get("/api/logs?phone=LWSIM000000000001");
            assertThat(gl.path("items").get(0).path("protocol").asText()).isEqualTo("gb32960");
            JsonNode gd = get("/api/logs/detail?id=" + gl.path("items").get(0).path("id").asLong());
            assertThat(gd.path("frame").path("fields").size()).isPositive();

            // 应答规则：位置查询改成回失败，平台马上收到 0x0001 结果 1
            assertThat(get("/api/replies").path("commands").toString()).contains("0x8201", "0x9208");
            post("/api/replies", Map.of("msgId", "0x8201", "behavior", "fail"));
            var m = platform.getCommandSender().send("13600000001", io.github.xiaowuiot.protocol.jt808.MessageId.LOCATION_QUERY, null,
                    5, java.util.concurrent.TimeUnit.SECONDS).get();
            assertThat(m.<io.github.xiaowuiot.protocol.jt808.body.GeneralResponse>getBody().getResult()).isEqualTo(1);
            assertThat(get("/api/replies").path("commands").get(6).path("hits").asLong()).isPositive();
            assertThat(raw("POST", "/api/replies", Map.of("msgId", "0x8201", "behavior", "custom", "customBody", "XYZ")).statusCode())
                    .isEqualTo(400);
            post("/api/replies/reset", Map.of());
            m = platform.getCommandSender().send("13600000001", io.github.xiaowuiot.protocol.jt808.MessageId.LOCATION_QUERY, null,
                    5, java.util.concurrent.TimeUnit.SECONDS).get();
            assertThat(m.getMsgId()).isEqualTo(io.github.xiaowuiot.protocol.jt808.MessageId.LOCATION_QUERY_RESPONSE);

            // 套用故障场景：鉴权失败，在线的设备重新上线后报鉴权被拒
            assertThat(get("/api/scenarios").toString()).contains("auth-fail", "overspeed");
            JsonNode f = post("/api/devices/faults", Map.of("phones", List.of("13600000001"), "add", List.of("auth-fail"), "faultScale", 0.05));
            assertThat(f.path("restarted").asInt()).isEqualTo(1);
            waitFor(() -> get("/api/devices/detail?phone=13600000001").path("detail").asText("").contains("鉴权被拒"));
            assertThat(get("/api/devices/detail?phone=13600000001").path("faults").toString()).contains("auth-fail");
            post("/api/devices/faults", Map.of("phones", List.of("13600000001"), "remove", List.of("auth-fail")));
            waitFor(() -> "online".equals(get("/api/devices/detail?phone=13600000001").path("status").asText()));

            // 定时任务：每秒发一次收藏的心跳，发 3 次自动停
            JsonNode fav = post("/api/favorites/add", Map.of("name", "心跳", "msg", "0x0002", "head", Map.of("version", "2013"),
                    "values", Map.of(), "modes", Map.of()));
            JsonNode task = post("/api/tasks/save", Map.of("name", "每秒心跳", "favoriteId", fav.path("id").asText(),
                    "phones", List.of("13600000001"), "intervalSec", 1, "maxRuns", 3));
            post("/api/tasks/start", Map.of("id", task.path("id").asText()));
            waitFor(() -> {
                JsonNode t = get("/api/tasks").get(0);
                return t.path("runs").asInt() == 3 && !t.path("running").asBoolean();
            });
            assertThat(get("/api/tasks").get(0).path("lastError").isNull()).isTrue();
            assertThat(raw("POST", "/api/tasks/save", Map.of("name", "x", "favoriteId", "nope", "phones", List.of("1"))).statusCode())
                    .isEqualTo(400);
            post("/api/tasks/delete", Map.of("id", task.path("id").asText()));
            assertThat(get("/api/tasks").size()).isZero();
        } finally {
            gb.stop();
        }
    }

    private JsonNode get(String path) {
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Wusim-Token", token).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(path + " " + r.body()).isEqualTo(200);
            return Core.JSON.readTree(r.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonNode post(String path, Object body) throws Exception {
        HttpResponse<String> r = raw("POST", path, body);
        assertThat(r.statusCode()).as(path + " " + r.body()).isEqualTo(200);
        return Core.JSON.readTree(r.body());
    }

    private HttpResponse<String> raw(String method, String path, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("X-Wusim-Token", token)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(Core.JSON.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void waitFor(BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + 30_000;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > until) {
                throw new AssertionError("等待超时");
            }
            Thread.sleep(100);
        }
    }
}
