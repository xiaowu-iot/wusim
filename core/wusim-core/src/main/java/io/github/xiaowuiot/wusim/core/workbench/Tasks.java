package io.github.xiaowuiot.wusim.core.workbench;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.Prefs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 定时任务（data/tasks.json）：每隔 N 秒把一条收藏的报文发给指定设备，变量、随机、自增每次各自代入。
 * 任务定义持久化；运行状态只在内存里，重启内核后都是停止的（不在后台偷偷发）。
 */
public final class Tasks implements AutoCloseable {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Task {
        public String id;
        public String name;
        public String favoriteId;
        public List<String> phones = new ArrayList<>();
        public int intervalSec = 10;
        /** 发多少次后自动停，0 表示一直发 */
        public int maxRuns;
    }

    private static final class State {
        volatile ScheduledFuture<?> future;
        volatile long runs;
        volatile long lastAt;
        volatile String lastError;
    }

    private static final ObjectMapper JSON = Core.JSON.copy().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;
    private final Prefs prefs;
    private final Workbench workbench;
    private final Consumer<Map<String, ?>> push;
    private final List<Task> tasks = new ArrayList<>();
    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "tasks");
        t.setDaemon(true);
        return t;
    });

    public Tasks(Path dataDir, Prefs prefs, Workbench workbench, Consumer<Map<String, ?>> push) {
        this.file = dataDir.resolve("tasks.json");
        this.prefs = prefs;
        this.workbench = workbench;
        this.push = push;
        if (Files.isRegularFile(file)) {
            try {
                tasks.addAll(List.of(JSON.readValue(file.toFile(), Task[].class)));
            } catch (IOException e) {
                Core.log("tasks.json 读不出来（" + e.getMessage() + "），从空列表开始");
            }
        }
    }

    public synchronized List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Task t : tasks) {
            out.add(view(t));
        }
        return out;
    }

    /** 新建或修改：{id?, name, favoriteId, phones, intervalSec, maxRuns}；正在跑的改完按新参数重启 */
    public synchronized Map<String, Object> save(JsonNode req) {
        Task t = new Task();
        t.id = req.path("id").asText("");
        t.name = req.path("name").asText("").trim();
        t.favoriteId = req.path("favoriteId").asText("");
        req.path("phones").forEach(p -> t.phones.add(p.asText()));
        t.intervalSec = req.path("intervalSec").asInt(10);
        t.maxRuns = req.path("maxRuns").asInt(0);
        if (t.name.isEmpty()) {
            throw new IllegalArgumentException("任务要起个名字");
        }
        if (favorite(t.favoriteId) == null) {
            throw new IllegalArgumentException("先选一条收藏的报文（在报文工作台点「收藏」）");
        }
        if (t.phones.isEmpty()) {
            throw new IllegalArgumentException("至少选一台设备");
        }
        if (t.intervalSec < 1 || t.intervalSec > 86400) {
            throw new IllegalArgumentException("间隔要在 1 ~ 86400 秒之间");
        }
        if (t.maxRuns < 0) {
            throw new IllegalArgumentException("次数不能是负数");
        }
        boolean running = false;
        if (t.id.isEmpty()) {
            t.id = UUID.randomUUID().toString();
            tasks.add(t);
        } else {
            int i = indexOf(t.id);
            if (i < 0) {
                throw new IllegalArgumentException("没有这个任务");
            }
            running = isRunning(t.id);
            stop(t.id);
            tasks.set(i, t);
        }
        persist();
        if (running) {
            start(t.id);
        }
        return view(t);
    }

    public synchronized Map<String, Object> delete(String id) {
        stop(id);
        tasks.removeIf(t -> t.id.equals(id));
        states.remove(id);
        persist();
        return Map.of("ok", true);
    }

    public synchronized Map<String, Object> start(String id) {
        Task t = find(id);
        State s = states.computeIfAbsent(id, k -> new State());
        if (s.future != null && !s.future.isDone()) {
            return view(t);
        }
        s.runs = 0;
        s.lastError = null;
        s.future = timer.scheduleAtFixedRate(() -> tick(t, s), 0, t.intervalSec, TimeUnit.SECONDS);
        pushState(t);
        return view(t);
    }

    public synchronized Map<String, Object> stop(String id) {
        State s = states.get(id);
        if (s != null && s.future != null) {
            s.future.cancel(false);
            s.future = null;
        }
        Task t = indexOf(id) >= 0 ? find(id) : null;
        if (t != null) {
            pushState(t);
            return view(t);
        }
        return Map.of("ok", true);
    }

    private void tick(Task t, State s) {
        try {
            Map<String, Object> fav = favorite(t.favoriteId);
            if (fav == null) {
                throw new IllegalStateException("收藏的报文已经删掉了");
            }
            ObjectNode req = JSON.createObjectNode();
            req.put("id", String.valueOf(fav.get("msg")));
            JsonNode head = JSON.valueToTree(fav.get("head"));
            req.set("head", head == null || head.isNull() ? JSON.createObjectNode() : head);
            req.put("follow", head == null || !head.path("follow").isBoolean() || head.path("follow").asBoolean());
            req.set("values", JSON.valueToTree(fav.get("values")));
            req.set("modes", JSON.valueToTree(fav.get("modes")));
            req.set("phones", JSON.valueToTree(t.phones));
            Map<String, Object> r = workbench.sendForm(req);
            s.lastError = ((List<?>) r.get("offline")).isEmpty() ? null : "不在线：" + r.get("offline");
        } catch (RuntimeException e) {
            s.lastError = e.getMessage();
        }
        s.runs++;
        s.lastAt = System.currentTimeMillis();
        if (t.maxRuns > 0 && s.runs >= t.maxRuns && s.future != null) {
            s.future.cancel(false);
            s.future = null;
        }
        pushState(t);
    }

    private Map<String, Object> favorite(String id) {
        return prefs.favorites().stream().filter(f -> id != null && id.equals(f.get("id"))).findFirst().orElse(null);
    }

    private boolean isRunning(String id) {
        State s = states.get(id);
        return s != null && s.future != null && !s.future.isDone();
    }

    private Map<String, Object> view(Task t) {
        State s = states.get(t.id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.id);
        m.put("name", t.name);
        m.put("favoriteId", t.favoriteId);
        Map<String, Object> fav = favorite(t.favoriteId);
        m.put("favoriteName", fav == null ? null : fav.get("name"));
        m.put("msg", fav == null ? null : fav.get("msg"));
        m.put("phones", t.phones);
        m.put("intervalSec", t.intervalSec);
        m.put("maxRuns", t.maxRuns);
        m.put("running", isRunning(t.id));
        m.put("runs", s == null ? 0 : s.runs);
        m.put("lastAt", s == null ? 0 : s.lastAt);
        m.put("lastError", s == null ? null : s.lastError);
        return m;
    }

    private void pushState(Task t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "task");
        m.put("task", view(t));
        push.accept(m);
    }

    private Task find(String id) {
        int i = indexOf(id);
        if (i < 0) {
            throw new IllegalArgumentException("没有这个任务");
        }
        return tasks.get(i);
    }

    private int indexOf(String id) {
        for (int i = 0; i < tasks.size(); i++) {
            if (tasks.get(i).id.equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private void persist() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("tasks.json.tmp");
            JSON.writeValue(tmp.toFile(), tasks);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Core.log("保存 tasks.json 失败：" + e.getMessage());
        }
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }
}
