package io.github.xiaowuiot.wusim.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Properties;

/**
 * 内核里到处要用的几样东西：版本号、JSON、日志。
 */
public final class Core {

    public static final ObjectMapper JSON = new ObjectMapper().disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);

    public static final String VERSION = loadVersion();

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static BufferedWriter logFile;

    private Core() {
    }

    private static String loadVersion() {
        try (InputStream in = Core.class.getResourceAsStream("/wusim-version.properties")) {
            Properties p = new Properties();
            if (in != null) {
                p.load(in);
            }
            String v = p.getProperty("version", "dev");
            return v.startsWith("$") ? "dev" : v;
        } catch (IOException e) {
            return "dev";
        }
    }

    static void openLog(Path dataDir) {
        try {
            Path f = dataDir.resolve("logs").resolve("core.log");
            logFile = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            logFile = null;
        }
    }

    /** 写一行日志：标准输出（外壳会转存）和 data/logs/core.log */
    public static synchronized void log(String msg) {
        String line = LocalDateTime.now().format(TS) + " " + msg;
        System.out.println(line);
        System.out.flush();
        if (logFile != null) {
            try {
                logFile.write(line);
                logFile.newLine();
                logFile.flush();
            } catch (IOException e) {
                // 日志写不进去不影响运行
            }
        }
    }
}
