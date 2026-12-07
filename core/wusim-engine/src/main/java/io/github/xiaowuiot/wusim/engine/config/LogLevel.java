package io.github.xiaowuiot.wusim.engine.config;

/**
 * 日志详细程度，映射到 slf4j-simple 的级别。
 * <ul>
 *     <li>quiet：只有警告和每 10 秒一行的汇总，压测时用</li>
 *     <li>info：上线、指令、场景事件（默认）</li>
 *     <li>debug：每一条收发的报文</li>
 * </ul>
 */
public enum LogLevel {

    QUIET("warn"), INFO("info"), DEBUG("debug");

    private final String slf4jLevel;

    LogLevel(String slf4jLevel) {
        this.slf4jLevel = slf4jLevel;
    }

    public String slf4jLevel() {
        return slf4jLevel;
    }

    public static LogLevel parse(String text) {
        return switch (text.trim().toLowerCase()) {
            case "quiet", "warn", "q" -> QUIET;
            case "info", "i" -> INFO;
            case "debug", "verbose", "d", "v" -> DEBUG;
            default -> throw new IllegalArgumentException("日志级别只能是 quiet、info、debug：" + text);
        };
    }

    /**
     * slf4j-simple 只在第一个 Logger 创建时读一次系统属性，必须在任何类拿 Logger 之前调用
     */
    public void install() {
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", slf4jLevel);
        System.setProperty("org.slf4j.simpleLogger.logFile", "System.out");
        System.setProperty("org.slf4j.simpleLogger.showDateTime", "true");
        System.setProperty("org.slf4j.simpleLogger.dateTimeFormat", "HH:mm:ss.SSS");
        System.setProperty("org.slf4j.simpleLogger.showThreadName", "false");
        System.setProperty("org.slf4j.simpleLogger.showShortLogName", "true");
        System.setProperty("org.slf4j.simpleLogger.levelInBrackets", "true");
        // Netty 自己的调试日志对使用者没有意义
        System.setProperty("org.slf4j.simpleLogger.log.io.netty", "warn");
        // 协议库的坏帧日志在坏帧场景里是预期内的，不刷屏
        if (this != DEBUG) {
            System.setProperty("org.slf4j.simpleLogger.log.io.github.xiaowuiot.protocol", "warn");
        }
    }
}
