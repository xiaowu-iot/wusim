package io.github.xiaowuiot.wusim.engine.config;

import io.github.xiaowuiot.protocol.jt808.Jt808Version;
import io.github.xiaowuiot.wusim.engine.fault.Fault;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OptionParserTest {

    private static SimulatorOptions run(String... args) {
        return switch (OptionParser.parse(args)) {
            case OptionParser.Run r -> r.options();
            case OptionParser.Help h -> throw new AssertionError("不应该是帮助");
        };
    }

    @Test
    void defaults() {
        SimulatorOptions o = run();
        assertThat(o.server()).isEqualTo(new ServerAddress("127.0.0.1", 7808));
        assertThat(o.gbServer().port()).isEqualTo(7814);
        assertThat(o.count()).isEqualTo(20);
        assertThat(o.versionMode()).isEqualTo(VersionMode.V2019);
        // 默认自动分配：1 号车正常，2 号车起每台一种场景
        assertThat(o.faults().faultsOf(1)).isEmpty();
        assertThat(o.faults().faultsOf(2)).containsExactly(Fault.BACKFILL);
        assertThat(o.faults().faultsOf(11)).containsExactly(Fault.OFFLINE);
        assertThat(o.faults().faultsOf(12)).isEmpty();
        assertThat(o.safetyInterval()).isEqualTo(Duration.ofMinutes(20));
        assertThat(o.routesFile()).isNull();
    }

    @Test
    void parsesAllForms() {
        SimulatorOptions o = run("--server", "10.0.0.5:9808", "-n", "300", "--version=mixed", "--interval", "500ms",
                "--fault", "overspeed=1-3", "-f", "emergency=3,5", "--gb-count", "4", "--gb-server", "10.0.0.6",
                "--no-video", "--quiet", "--duration", "5m", "--start-phone", "13900000000", "--routes", "my.routes");
        assertThat(o.server()).isEqualTo(new ServerAddress("10.0.0.5", 9808));
        assertThat(o.count()).isEqualTo(300);
        assertThat(o.versionMode().versionOf(1)).isEqualTo(Jt808Version.V2019);
        assertThat(o.versionMode().versionOf(2)).isEqualTo(Jt808Version.V2013);
        assertThat(o.versionMode().versionOf(3)).isEqualTo(Jt808Version.V2011);
        assertThat(o.reportInterval()).isEqualTo(Duration.ofMillis(500));
        assertThat(o.faults().faultsOf(3)).containsExactlyInAnyOrder(Fault.OVERSPEED, Fault.EMERGENCY);
        assertThat(o.faults().faultsOf(4)).isEmpty();
        assertThat(o.gbServer()).isEqualTo(new ServerAddress("10.0.0.6", 7814));
        assertThat(o.video()).isFalse();
        assertThat(o.logLevel()).isEqualTo(LogLevel.QUIET);
        assertThat(o.duration()).isEqualTo(Duration.ofMinutes(5));
        assertThat(o.phoneOf(300)).isEqualTo("13900000299");
        assertThat(o.routesFile()).isEqualTo(Path.of("my.routes"));
    }

    @Test
    void helpAndErrors() {
        assertThat(OptionParser.parse("--help")).isInstanceOf(OptionParser.Help.class);
        assertThat(OptionParser.usage()).contains("--server", "--fault", "backfill");
        assertThatThrownBy(() -> OptionParser.parse("--nope")).hasMessageContaining("不认识");
        assertThatThrownBy(() -> OptionParser.parse("--count")).hasMessageContaining("缺少值");
        assertThatThrownBy(() -> OptionParser.parse("--count", "x")).hasMessageContaining("不是数字");
        assertThatThrownBy(() -> OptionParser.parse("--fault", "flying=1")).hasMessageContaining("没有这个故障场景");
        assertThatThrownBy(() -> OptionParser.parse("-n", "5", "--fault", "drift=9")).hasMessageContaining("超出");
        assertThatThrownBy(() -> OptionParser.parse("--version", "2020")).hasMessageContaining("2019");
    }
}
