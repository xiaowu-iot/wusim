package io.github.xiaowuiot.wusim.core.http;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 前端文件（Vite 打包出来的 dist）。找不到的路径回退到 index.html，交给前端路由。
 */
final class StaticFiles {

    record File(byte[] bytes, String contentType, boolean immutable) {
    }

    private static final Map<String, String> TYPES = Map.ofEntries(
            Map.entry("html", "text/html; charset=utf-8"),
            Map.entry("js", "text/javascript; charset=utf-8"),
            Map.entry("mjs", "text/javascript; charset=utf-8"),
            Map.entry("css", "text/css; charset=utf-8"),
            Map.entry("json", "application/json; charset=utf-8"),
            Map.entry("svg", "image/svg+xml"),
            Map.entry("png", "image/png"),
            Map.entry("ico", "image/x-icon"),
            Map.entry("woff2", "font/woff2"),
            Map.entry("txt", "text/plain; charset=utf-8"));

    private static final byte[] NO_UI = ("<!doctype html><meta charset=utf-8><title>Wusim</title>"
            + "<p style='font-family:sans-serif;padding:40px'>Wusim 内核在运行，但没有找到界面文件（web 目录）。</p>")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private final Path root;
    private final Map<String, File> cache = new ConcurrentHashMap<>();

    private StaticFiles(Path root) {
        this.root = root;
    }

    static StaticFiles of(Path root) {
        return new StaticFiles(root);
    }

    File get(String path) {
        if (path.contains("..") || path.contains("\\")) {
            return null;
        }
        String rel = path.equals("/") ? "index.html" : path.substring(1);
        return cache.computeIfAbsent(rel, this::load);
    }

    private File load(String rel) {
        Path p = root.resolve(rel).normalize();
        if (!p.startsWith(root) || !Files.isRegularFile(p)) {
            if (rel.contains(".") && !rel.endsWith(".html")) {
                return null;
            }
            p = root.resolve("index.html");
            if (!Files.isRegularFile(p)) {
                return new File(NO_UI, TYPES.get("html"), false);
            }
        }
        try {
            String name = p.getFileName().toString();
            String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase();
            // Vite 打包的 assets/ 文件名带哈希，可以长期缓存
            boolean immutable = rel.startsWith("assets/");
            return new File(Files.readAllBytes(p), TYPES.getOrDefault(ext, "application/octet-stream"), immutable);
        } catch (IOException e) {
            return null;
        }
    }
}
