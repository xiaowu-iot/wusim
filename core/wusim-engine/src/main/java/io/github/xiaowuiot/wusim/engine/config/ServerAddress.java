package io.github.xiaowuiot.wusim.engine.config;

/**
 * 服务器地址，命令行里写成 {@code host:port}。
 */
public record ServerAddress(String host, int port) {

    public ServerAddress {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("服务器地址不能为空");
        }
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException("端口不合法：" + port);
        }
    }

    /**
     * 解析 {@code host:port}；只写端口时主机按 127.0.0.1，只写主机时用默认端口
     */
    public static ServerAddress parse(String text, int defaultPort) {
        String s = text.trim();
        int colon = s.lastIndexOf(':');
        if (colon < 0) {
            return s.chars().allMatch(Character::isDigit)
                    ? new ServerAddress("127.0.0.1", Integer.parseInt(s))
                    : new ServerAddress(s, defaultPort);
        }
        String host = colon == 0 ? "127.0.0.1" : s.substring(0, colon);
        try {
            return new ServerAddress(host, Integer.parseInt(s.substring(colon + 1)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("地址格式应为 host:port：" + text);
        }
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
