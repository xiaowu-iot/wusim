package io.github.xiaowuiot.wusim.schema;

import java.util.List;

/**
 * 一条消息的表单描述
 *
 * @param id        消息 ID，如 0x0200
 * @param i18n      名字的多语言键
 * @param name      中文名
 * @param group     分组键（终端管理、位置报警……）
 * @param direction up 终端 → 平台，down 平台 → 终端
 * @param versions  哪些协议版本有这条消息
 * @param buildable 能不能用表单生成（没有表单的只能解析）
 * @param fields    消息体字段，消息头（版本、终端号、流水号）各消息一样，不在这里
 */
public record MessageDef(String id, String i18n, String name, String group, String direction, List<String> versions,
                         boolean buildable, List<FieldDef> fields) {
}
