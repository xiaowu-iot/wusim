package io.github.xiaowuiot.wusim.engine.jt808;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 断线重连的指数退避：1、2、4、8……秒，封顶后不再增长；每次再加最多 20% 的随机抖动，
 * 避免平台重启后几千台车在同一秒一起重连（惊群）。连上之后 {@link #reset()}。
 * <p>
 * 不是线程安全的，每台终端一个，只在终端自己的线程里用。
 */
public final class Backoff {

    private final long initialMillis;
    private final long maxMillis;
    private long nextMillis;

    public Backoff(Duration initial, Duration max) {
        this.initialMillis = initial.toMillis();
        this.maxMillis = max.toMillis();
        this.nextMillis = initialMillis;
    }

    public Duration next() {
        long base = Math.min(nextMillis, maxMillis);
        nextMillis = Math.min(nextMillis * 2, maxMillis);
        return Duration.ofMillis(base + ThreadLocalRandom.current().nextLong(Math.max(1, base / 5)));
    }

    public void reset() {
        nextMillis = initialMillis;
    }
}
