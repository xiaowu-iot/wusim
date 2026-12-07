package io.github.xiaowuiot.wusim.core.http;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Catalog;
import io.github.xiaowuiot.protocol.gb28181.manscdp.Keepalive;
import io.github.xiaowuiot.protocol.gb28181.server.Credential;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181Listener;
import io.github.xiaowuiot.protocol.gb28181.server.Gb28181SipServer;
import io.github.xiaowuiot.protocol.gb28181.server.SipDevice;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 国标设备经内核接口端到端：协议库的平台端 SIP 服务当平台，建设备 → 上线注册 → 查目录 → 日志里有 SIP → 工作台发心跳 → 下线
 */
class GbApiTest {

    @TempDir
    Path dir;

    private Gb28181SipServer platform;
    private CoreServer core;
    private String base;
    private String token;
    private final HttpClient http = HttpClient.newHttpClient();
    private final AtomicInteger keepalives = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        platform = Gb28181SipServer.builder().serverId("34020000002000000001").host("127.0.0.1").bindAddress("127.0.0.1")
                .port(0)
                .authenticator((id, req, remote) -> CompletableFuture.completedFuture(Credential.password("12345678", null)))
                .listener(new Gb28181Listener() {
                    @Override
                    public void onKeepalive(SipDevice device, Keepalive keepalive) {
                        keepalives.incrementAndGet();
                    }
                })
                .build();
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
    @Timeout(60)
    void gbDeviceThroughApi() throws Exception {
        JsonNode b = post("/api/devices/batch", Map.of("protocol", "gb28181", "count", 2, "startPhone", "34020000001320000001",
                "plate", "摄像机{01}", "host", "127.0.0.1", "port", platform.getPort(), "heartbeatInterval", 60,
                "channelCount", 2, "gb", Map.of("catalogPerPacket", 1), "online", true));
        assertThat(b.path("last").asText()).isEqualTo("34020000001320000002");
        waitFor(() -> get("/api/devices").path("stats").path("online").asInt() == 2);

        JsonNode dev = get("/api/devices").path("devices").get(1);
        assertThat(dev.path("protocol").asText()).isEqualTo("gb28181");
        assertThat(dev.path("gb").path("channels").size()).isEqualTo(2);
        assertThat(dev.path("gb").path("channels").get(0).path("id").asText()).isEqualTo("34020000001310000002");

        Catalog c = platform.queryCatalog("34020000001320000001").get(8, TimeUnit.SECONDS);
        assertThat(c.items).hasSize(2);

        JsonNode detail = get("/api/devices/detail?phone=34020000001320000001");
        assertThat(detail.path("gbRuntime").path("register").asText()).isEqualTo("registered");
        // 设备发完最后一包才记日志，平台可能先收到应答，等一下
        waitFor(() -> get("/api/devices/detail?phone=34020000001320000001").path("gbRuntime").path("notes").toString().contains("回目录"));

        // 收发日志里是 SIP：消息 ID 是方法名，详情能拆出 MANSCDP 字段树
        waitFor(() -> get("/api/logs?phone=34020000001320000001").toString().contains("Response/Catalog"));
        waitFor(() -> get("/api/logs?phone=34020000001320000001").toString().contains("Notify/Keepalive"));
        JsonNode logs = get("/api/logs?phone=34020000001320000001");
        assertThat(logs.toString()).contains("REGISTER", "401", "Notify/Keepalive");
        long id = 0;
        for (JsonNode e : logs.path("items")) {
            if (e.path("name").asText().equals("Response/Catalog")) {
                id = e.path("id").asLong();
            }
        }
        JsonNode d = get("/api/logs/detail?id=" + id);
        assertThat(d.path("sip").path("tree").toString()).contains("SumNum", "DeviceList");

        // 工作台：模板替换变量后发出去，平台收到心跳
        JsonNode tpl = get("/api/gb/templates");
        String keepalive = null;
        for (JsonNode t : tpl) {
            if (t.path("id").asText().equals("keepalive")) {
                keepalive = t.path("text").asText();
            }
        }
        JsonNode parsed = post("/api/gb/parse", Map.of("text", keepalive));
        assertThat(parsed.path("tree").toString()).contains("Keepalive");
        int before = keepalives.get();
        JsonNode sent = post("/api/gb/send", Map.of("phones", List.of("34020000001320000001"), "text", keepalive));
        assertThat(sent.path("devices").asInt()).isEqualTo(1);
        waitFor(() -> keepalives.get() > before);

        post("/api/devices/offline", Map.of("phones", List.of()));
        waitFor(() -> platform.devices().isEmpty());
    }

    private JsonNode get(String path) {
        try {
            HttpResponse<String> r = raw("GET", path, null);
            JsonNode n = Core.JSON.readTree(r.body());
            if (r.statusCode() != 200) {
                throw new AssertionError(path + " → " + r.statusCode() + " " + r.body());
            }
            return n.has("data") ? n.path("data") : n;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private JsonNode post(String path, Object body) throws Exception {
        HttpResponse<String> r = raw("POST", path, body);
        JsonNode n = Core.JSON.readTree(r.body());
        assertThat(r.statusCode()).as(path + " " + r.body()).isEqualTo(200);
        return n.has("data") ? n.path("data") : n;
    }

    private HttpResponse<String> raw(String method, String path, Object body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("X-Wusim-Token", token);
        b = "GET".equals(method) ? b.GET() : b.POST(HttpRequest.BodyPublishers.ofString(Core.JSON.writeValueAsString(body)));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void waitFor(BooleanSupplier c) throws InterruptedException {
        long until = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < until) {
            if (c.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("等待超时");
    }
}
