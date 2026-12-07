package io.github.xiaowuiot.wusim.schema.jt808;

import io.github.xiaowuiot.protocol.codec.inspect.Frame;
import io.github.xiaowuiot.protocol.jt808.inspect.Jt808Inspector;
import io.github.xiaowuiot.wusim.schema.FieldDef;
import io.github.xiaowuiot.wusim.schema.MessageDef;
import io.github.xiaowuiot.wusim.schema.Values;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Jt808FormsTest {

    private static final ZoneId BJ = ZoneId.of("Asia/Shanghai");
    private final Jt808Schemas schemas = new Jt808Schemas();
    private final Jt808Inspector inspector = new Jt808Inspector();

    /**
     * 每条有表单的消息，在它支持的每个版本下：默认值生成 → 协议库解析器没有问题 → 解析回填得到同样的值
     */
    @Test
    void everyMessageRoundTripsWithDefaults() {
        for (MessageDef m : schemas.catalog()) {
            if (!m.buildable()) {
                continue;
            }
            MessageDef full = schemas.get(m.id());
            for (String ver : full.versions()) {
                Map<String, Object> values = defaults(full.fields(), ver);
                values.replaceAll((k, v) -> "${authCode}".equals(v) ? "AUTH0001" : v);
                if (values.containsKey("time")) {
                    values.put("time", "2026-12-06 10:20:30");
                }
                Jt808Forms.Head head = new Jt808Forms.Head(ver, "13800000001", 7);
                byte[] wire = Jt808Forms.build(m.id(), head, new Values(values), BJ);

                Frame f = inspector.inspect(wire).get(0);
                assertThat(f.getProblems()).as("%s %s 解析器发现的问题", m.id(), ver)
                        .allMatch(p -> p.contains("还没有实现"));

                Jt808Forms.Parsed p = Jt808Forms.parse(wire);
                assertThat(p.problem()).as("%s %s", m.id(), ver).isNull();
                assertThat(p.messageId()).isEqualTo(Jt808Schemas.CUSTOM.equals(m.id()) ? Jt808Schemas.CUSTOM : m.id());
                assertThat(p.head().phone()).isEqualTo(ver.equals("2019") ? "00000000013800000001" : "013800000001");
                assertThat(p.head().serial()).isEqualTo(7);
                // 2011 和 2013 的消息头一样，只有注册消息能看出是 2011
                if (!ver.equals("2011") || m.id().equals("0x0100")) {
                    assertThat(p.head().version()).as("%s %s 版本", m.id(), ver).isEqualTo(ver);
                }
                // 回填的值再生成一遍，字节一模一样
                byte[] again = Jt808Forms.build(p.messageId(), head, new Values(p.values()), BJ);
                assertThat(HexFormat.of().formatHex(again)).as("%s %s 回填后再生成", m.id(), ver)
                        .isEqualTo(HexFormat.of().formatHex(wire));
            }
        }
    }

    @Test
    void locationWithAllExtrasRoundTrips() {
        Map<String, Object> v = new LinkedHashMap<>(Jt808Schemas.locationDefaults());
        v.put("time", "2026-12-06 08:00:00");
        v.put("lat", -33.856784);
        v.put("lng", -70.123456);
        v.put("alarm", 0x80000003L);
        v.put("extras", List.of(
                Map.of("id", "0x01", "value", 12345.6), Map.of("id", "0x02", "value", 45.5),
                Map.of("id", "0x03", "value", 60.1), Map.of("id", "0x04", "value", 9),
                Map.of("id", "0x06", "value", -12), Map.of("id", "0x11", "posType", "0", "areaId", 0),
                Map.of("id", "0x12", "posType", "2", "areaId", 77, "inOut", "1"),
                Map.of("id", "0x13", "roadId", 5, "seconds", 30, "tooLong", "1"),
                Map.of("id", "0x25", "value", 0x13), Map.of("id", "0x2A", "value", 1),
                Map.of("id", "0x2B", "ad0", 100, "ad1", 200), Map.of("id", "0x30", "value", 31),
                Map.of("id", "0x31", "value", 9), Map.of("id", "raw", "rawId", "E1", "rawValue", "0102030405")));
        byte[] wire = Jt808Forms.build("0x0200", new Jt808Forms.Head("2019", "13800000001", 1), new Values(v), BJ);
        Jt808Forms.Parsed p = Jt808Forms.parse(wire);
        assertThat(p.problem()).isNull();
        assertThat(p.values().get("lat")).isEqualTo(-33.856784);
        assertThat(p.values().get("lng")).isEqualTo(-70.123456);
        // 南纬、西经位自动置上
        assertThat((long) p.values().get("status") & 0b1100).isEqualTo(0b1100);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> extras = (List<Map<String, Object>>) p.values().get("extras");
        assertThat(extras).hasSize(14);
        assertThat(extras.get(4)).containsEntry("value", -12);
        assertThat(extras.get(5)).containsEntry("posType", "0");
        assertThat(extras.get(13)).containsEntry("rawId", "E1").containsEntry("rawValue", "0102030405");
        assertThat(inspector.inspect(wire).get(0).getProblems()).isEmpty();
    }

    @Test
    void unknownMessageFallsBackToCustom() {
        byte[] wire = Jt808Forms.build("custom", new Jt808Forms.Head("2013", "13800000001", 3),
                new Values(Map.of("msgId", "0F01", "body", "7E7D01")), BJ);
        // 消息体里的 7E、7D 被转义
        assertThat(HexFormat.of().withUpperCase().formatHex(wire)).contains("7D027D0101");
        Jt808Forms.Parsed p = Jt808Forms.parse(wire);
        assertThat(p.messageId()).isEqualTo("custom");
        assertThat(p.realId()).isEqualTo("0x0F01");
        assertThat(p.values()).containsEntry("msgId", "0F01").containsEntry("body", "7E7D01");
    }

    @Test
    void customRowsAreComposedInOrder() {
        byte[] wire = Jt808Forms.build("custom", new Jt808Forms.Head("2013", "13800000001", 3), new Values(Map.of(
                "msgId", "0F01", "body", "FFFF",
                "rows", List.of(Map.of("rowType", "byte", "value", "1"), Map.of("rowType", "word", "value", "0x0203"),
                        Map.of("rowType", "dword", "value", "4"), Map.of("rowType", "bcd", "rowLen", 3, "value", "1234"),
                        Map.of("rowType", "string", "rowLen", 4, "value", "AB"), Map.of("rowType", "bytes", "value", "0A0B")))), BJ);
        Jt808Forms.Parsed p = Jt808Forms.parse(wire);
        // 有字段时忽略十六进制消息体
        assertThat(p.values()).containsEntry("body", "01" + "0203" + "00000004" + "001234" + "41420000" + "0A0B");
    }

    @Test
    void retargetReplacesPhoneAndSerialAndKeepsBody() {
        Map<String, Object> v = new LinkedHashMap<>(Jt808Schemas.locationDefaults());
        v.put("time", "2026-12-06 08:00:00");
        byte[] wire = Jt808Forms.build("0x0200", new Jt808Forms.Head("2013", "13800000001", 5), new Values(v), BJ);
        byte[] moved = Jt808Forms.retarget(wire, "13900000009", 77);
        Jt808Forms.Parsed p = Jt808Forms.parse(moved);
        assertThat(p.head().phone()).isEqualTo("013900000009");
        assertThat(p.head().serial()).isEqualTo(77);
        assertThat(p.values()).isEqualTo(Jt808Forms.parse(wire).values());
        assertThat(inspector.inspect(moved).get(0).getProblems()).isEmpty();
        assertThatThrownBy(() -> Jt808Forms.retarget(wire, "13900000009123", 1)).hasMessageContaining("放不进");
    }

    @Test
    void brokenBodyIsReportedAndFallsBackToHex() {
        // 0x0200 消息体只有 4 字节
        byte[] wire = Jt808Forms.build("custom", new Jt808Forms.Head("2013", "13800000001", 3),
                new Values(Map.of("msgId", "0200", "body", "00000001")), BJ);
        Jt808Forms.Parsed p = Jt808Forms.parse(wire);
        assertThat(p.messageId()).isEqualTo("custom");
        assertThat(p.problem()).isNotNull();
    }

    @Test
    void fixRecomputesLengthAndChecksum() {
        byte[] good = Jt808Forms.build("0x0002", new Jt808Forms.Head("2013", "13800000001", 1), new Values(Map.of()), BJ);
        byte[] bad = good.clone();
        bad[bad.length - 2] ^= 0x01;
        assertThat(inspector.inspect(bad).get(0).getProblems()).isNotEmpty();
        assertThat(Jt808Forms.fix(bad)).isEqualTo(good);
    }

    @Test
    void invalidValuesAreReportedWithFieldName() {
        assertThatThrownBy(() -> Jt808Forms.build("0x0200", new Jt808Forms.Head("2019", "13800000001", 1),
                new Values(Map.of("lat", 95)), BJ)).hasMessageContaining("lat");
        assertThatThrownBy(() -> Jt808Forms.build("0x0002", new Jt808Forms.Head("2013", "1380000000123", 1),
                new Values(Map.of()), BJ)).hasMessageContaining("12 位");
        assertThatThrownBy(() -> Jt808Forms.build("0x0001", new Jt808Forms.Head("2013", "13800000001", 1),
                new Values(Map.of("replyId", "12345")), BJ)).isInstanceOf(IllegalArgumentException.class);
    }

    private static Map<String, Object> defaults(List<FieldDef> fields, String ver) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (FieldDef f : fields) {
            if (f.appliesTo(ver)) {
                m.put(f.key, f.def);
            }
        }
        return m;
    }
}
