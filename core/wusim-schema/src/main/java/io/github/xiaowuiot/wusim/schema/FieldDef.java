package io.github.xiaowuiot.wusim.schema;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表单里的一个字段。界面按 type 画控件，按 versions 决定当前协议版本下显示不显示。
 * <p>
 * 类型：
 * <ul>
 *   <li>{@code number}：整数，min / max 限范围</li>
 *   <li>{@code decimal}：小数，scale 是小数位数（比如经纬度 6 位、速度 1 位）</li>
 *   <li>{@code text}：文本（GBK），len 是固定字节长度（不够补 0），lenByVersion 按版本不同</li>
 *   <li>{@code hex}：十六进制字节，len 是固定字节数（null 表示不限）</li>
 *   <li>{@code time}：时间 yyyy-MM-dd HH:mm:ss，空表示「现在」</li>
 *   <li>{@code select}：下拉，options 里的 value</li>
 *   <li>{@code bits}：位开关网格，size 位，bits 里是每一位的名字；值是整数</li>
 *   <li>{@code list}：可增删的列表，每一项是一组 item 字段，值是对象数组</li>
 *   <li>{@code variants}：可增删的列表，每一项先选种类（variants 里的 value，存在 {@code id} 键上），再填这一种的字段</li>
 * </ul>
 * 名字都有 i18n 键和中文默认值，界面按当前语言取，取不到就用中文。
 */
public final class FieldDef {

    public String key;
    public String i18n;
    public String name;
    public String type;
    public Object def;
    public Long min;
    public Long max;
    public Integer scale;
    public String unit;
    public Integer len;
    public Map<String, Integer> lenByVersion;
    /** 只在这些版本里有，null 表示所有版本 */
    public List<String> versions;
    public String help;
    public String helpI18n;
    public List<Option> options;
    public Integer size;
    public List<Bit> bits;
    public List<FieldDef> item;
    public List<Variant> variants;
    /** 只读：由别的字段算出来（比如南纬、西经位由经纬度正负决定） */
    public Boolean readonly;

    public record Option(String value, String i18n, String name) {
    }

    /**
     * 位开关的一格
     *
     * @param auto     由别的字段决定，界面上不能点
     * @param versions 只在这些版本里有意义，null 表示所有版本；其他版本显示成「保留」
     */
    public record Bit(int bit, String i18n, String name, Boolean auto, List<String> versions) {
    }

    public record Variant(String value, String i18n, String name, List<FieldDef> fields) {
    }

    private FieldDef(String key, String type, String i18n, String name) {
        this.key = key;
        this.type = type;
        this.i18n = i18n;
        this.name = name;
    }

    public static FieldDef of(String key, String type, String i18n, String name) {
        return new FieldDef(key, type, i18n, name);
    }

    public FieldDef def(Object v) {
        this.def = v;
        return this;
    }

    public FieldDef range(long min, long max) {
        this.min = min;
        this.max = max;
        return this;
    }

    public FieldDef scale(int s) {
        this.scale = s;
        return this;
    }

    public FieldDef unit(String u) {
        this.unit = u;
        return this;
    }

    public FieldDef len(int l) {
        this.len = l;
        return this;
    }

    public FieldDef lenByVersion(int v2011, int v2013, int v2019) {
        lenByVersion = new LinkedHashMap<>();
        lenByVersion.put("2011", v2011);
        lenByVersion.put("2013", v2013);
        lenByVersion.put("2019", v2019);
        return this;
    }

    public FieldDef versions(String... v) {
        this.versions = Arrays.asList(v);
        return this;
    }

    public FieldDef help(String i18n, String text) {
        this.helpI18n = i18n;
        this.help = text;
        return this;
    }

    public FieldDef option(String value, String i18n, String name) {
        if (options == null) {
            options = new ArrayList<>();
        }
        options.add(new Option(value, i18n, name));
        return this;
    }

    public FieldDef size(int s) {
        this.size = s;
        return this;
    }

    public FieldDef bit(int bit, String i18n, String name) {
        return bit(bit, i18n, name, null, (String[]) null);
    }

    public FieldDef bit(int bit, String i18n, String name, Boolean auto, String... versions) {
        if (bits == null) {
            bits = new ArrayList<>();
        }
        bits.add(new Bit(bit, i18n, name, auto, versions == null ? null : Arrays.asList(versions)));
        return this;
    }

    public FieldDef item(FieldDef... fields) {
        this.item = List.of(fields);
        return this;
    }

    public FieldDef variant(String value, String i18n, String name, FieldDef... fields) {
        if (variants == null) {
            variants = new ArrayList<>();
        }
        variants.add(new Variant(value, i18n, name, List.of(fields)));
        return this;
    }

    public FieldDef readonly() {
        this.readonly = true;
        return this;
    }

    /** 这个版本下的字节长度（text / hex） */
    public Integer lenFor(String version) {
        if (lenByVersion != null && lenByVersion.containsKey(version)) {
            return lenByVersion.get(version);
        }
        return len;
    }

    public boolean appliesTo(String version) {
        return versions == null || versions.contains(version);
    }
}
