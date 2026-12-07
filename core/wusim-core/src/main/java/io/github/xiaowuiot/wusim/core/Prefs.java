package io.github.xiaowuiot.wusim.core;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 设置（data/settings.json）和收藏的报文（data/favorites.json）。
 */
public final class Prefs {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Settings {
        /** 设备时区：报文里「当前时间」按它算 */
        public String timeZone = "Asia/Shanghai";
        /** 收发日志按天写盘（data/logs/traffic-日期.log） */
        public boolean logToDisk = true;
        public int logRetentionDays = 7;
        /** 启动时自动检查更新 */
        public boolean autoCheckUpdate = true;
        /** 国标设备推本地视频文件用的 ffmpeg，空用 PATH 里的 */
        public String ffmpegPath = "";

        public ZoneId zone() {
            try {
                return ZoneId.of(timeZone);
            } catch (DateTimeException e) {
                return ZoneId.of("Asia/Shanghai");
            }
        }
    }

    private static final ObjectMapper JSON = Core.JSON.copy().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path settingsFile;
    private final Path favoritesFile;
    private volatile Settings settings;
    private final List<Map<String, Object>> favorites;
    private final List<Consumer<Settings>> listeners = new ArrayList<>();

    public Prefs(Path dataDir) {
        this.settingsFile = dataDir.resolve("settings.json");
        this.favoritesFile = dataDir.resolve("favorites.json");
        Settings s = read(settingsFile, new TypeReference<Settings>() {
        });
        this.settings = s == null ? new Settings() : s;
        List<Map<String, Object>> f = read(favoritesFile, new TypeReference<List<Map<String, Object>>>() {
        });
        this.favorites = f == null ? new ArrayList<>() : new ArrayList<>(f);
    }

    public Settings settings() {
        return settings;
    }

    public void onChange(Consumer<Settings> l) {
        listeners.add(l);
        l.accept(settings);
    }

    public synchronized Settings update(JsonNode req) {
        Settings s = JSON.convertValue(JSON.valueToTree(settings), Settings.class);
        if (req.has("timeZone")) {
            String z = req.path("timeZone").asText();
            try {
                ZoneId.of(z);
            } catch (DateTimeException e) {
                throw new IllegalArgumentException("不认识的时区：" + z);
            }
            s.timeZone = z;
        }
        if (req.has("logToDisk")) {
            s.logToDisk = req.path("logToDisk").asBoolean();
        }
        if (req.has("logRetentionDays")) {
            int d = req.path("logRetentionDays").asInt();
            if (d < 1 || d > 365) {
                throw new IllegalArgumentException("日志保留天数要在 1 ~ 365 之间");
            }
            s.logRetentionDays = d;
        }
        if (req.has("autoCheckUpdate")) {
            s.autoCheckUpdate = req.path("autoCheckUpdate").asBoolean();
        }
        if (req.has("ffmpegPath")) {
            s.ffmpegPath = req.path("ffmpegPath").asText("").trim();
        }
        settings = s;
        write(settingsFile, s);
        listeners.forEach(l -> l.accept(s));
        return s;
    }

    public synchronized List<Map<String, Object>> favorites() {
        return new ArrayList<>(favorites);
    }

    /** {name, msg, head, values, modes} */
    public synchronized Map<String, Object> addFavorite(JsonNode req) {
        String name = req.path("name").asText("").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("收藏要起个名字");
        }
        if (favorites.size() >= 500) {
            throw new IllegalArgumentException("收藏最多 500 条");
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("id", UUID.randomUUID().toString());
        f.put("name", name);
        f.put("msg", req.path("msg").asText());
        f.put("head", JSON.convertValue(req.path("head"), Object.class));
        f.put("values", JSON.convertValue(req.path("values"), Object.class));
        f.put("modes", JSON.convertValue(req.path("modes"), Object.class));
        f.put("createdAt", System.currentTimeMillis());
        favorites.add(f);
        write(favoritesFile, favorites);
        return f;
    }

    public synchronized Map<String, Object> deleteFavorite(String id) {
        boolean removed = favorites.removeIf(f -> id.equals(f.get("id")));
        write(favoritesFile, favorites);
        return Map.of("deleted", removed);
    }

    private static <T> T read(Path f, TypeReference<T> type) {
        if (!Files.isRegularFile(f)) {
            return null;
        }
        try {
            return JSON.readValue(f.toFile(), type);
        } catch (IOException e) {
            Core.log(f.getFileName() + " 读不出来（" + e.getMessage() + "），用默认值");
            return null;
        }
    }

    private static void write(Path f, Object o) {
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            JSON.writeValue(tmp.toFile(), o);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Core.log("保存 " + f.getFileName() + " 失败：" + e.getMessage());
        }
    }
}
