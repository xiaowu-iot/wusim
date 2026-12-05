package io.github.xiaowuiot.wusim.engine;

import io.github.xiaowuiot.wusim.engine.config.OptionParser;
import io.github.xiaowuiot.wusim.engine.config.SimulatorOptions;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 命令行入口：{@code java -jar wusim-core.jar sim --server 127.0.0.1:7808 --count 20 ...}，参数见 {@code --help}。
 * <p>
 * 这个类里不能有静态的 Logger：日志级别由命令行决定，必须在第一个 Logger 创建之前设置好。
 */
public final class SimulatorApplication {

    private SimulatorApplication() {
    }

    public static void main(String[] args) throws InterruptedException {
        System.setProperty("java.awt.headless", "true");
        SimulatorOptions options;
        try {
            switch (OptionParser.parse(args)) {
                case OptionParser.Help h -> {
                    System.out.print(h.text());
                    return;
                }
                case OptionParser.Run r -> options = r.options();
            }
        } catch (IllegalArgumentException e) {
            System.err.println("参数错误：" + e.getMessage());
            System.err.println("用 --help 查看用法");
            System.exit(2);
            return;
        }
        options.logLevel().install();

        Simulator simulator;
        try {
            simulator = new Simulator(options);
        } catch (IllegalArgumentException e) {
            System.err.println("启动失败：" + e.getMessage());
            System.exit(2);
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        Thread hook = new Thread(() -> {
            simulator.close();
            done.countDown();
        }, "shutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        simulator.printBanner(System.out);
        simulator.start();
        if (options.duration().isZero()) {
            done.await();
            return;
        }
        // 定时运行（压测、CI 里用）：到点自己退出
        if (!done.await(options.duration().toMillis(), TimeUnit.MILLISECONDS)) {
            Runtime.getRuntime().removeShutdownHook(hook);
            simulator.close();
        }
    }
}
