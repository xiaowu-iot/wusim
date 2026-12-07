package io.github.xiaowuiot.wusim.engine.gb28181;

import io.github.xiaowuiot.protocol.gb28181.manscdp.PtzCmd;

import java.util.ArrayList;
import java.util.List;

/**
 * 把云台指令（PTZCmd 第 4 字节的指令码 + 数据 1~3）翻成人能看懂的话
 */
final class Ptz {

    private Ptz() {
    }

    /** 日志里显示的中文，比如「左上，水平速度 128，垂直速度 64」 */
    static String describe(PtzCmd c) {
        int code = c.code();
        if (code == 0) {
            return "停止";
        }
        if (code == PtzCmd.PRESET_SET || code == PtzCmd.PRESET_CALL || code == PtzCmd.PRESET_DELETE) {
            String op = code == PtzCmd.PRESET_SET ? "设置" : code == PtzCmd.PRESET_CALL ? "调用" : "删除";
            return op + "预置位 " + c.data2();
        }
        if ((code & 0xF0) == 0x40) {
            List<String> parts = new ArrayList<>();
            if ((code & 0x01) != 0) {
                parts.add("聚焦远");
            }
            if ((code & 0x02) != 0) {
                parts.add("聚焦近");
            }
            if ((code & 0x04) != 0) {
                parts.add("光圈放大");
            }
            if ((code & 0x08) != 0) {
                parts.add("光圈缩小");
            }
            if (parts.isEmpty()) {
                return "聚焦光圈停止";
            }
            return String.join("、", parts) + "，速度 " + Math.max(c.data1(), c.data2());
        }
        if ((code & 0xC0) == 0) {
            StringBuilder dir = new StringBuilder();
            if ((code & 0x04) != 0) {
                dir.append("下");
            }
            if ((code & 0x08) != 0) {
                dir.append("上");
            }
            String lr = (code & 0x02) != 0 ? "左" : (code & 0x01) != 0 ? "右" : "";
            List<String> parts = new ArrayList<>();
            if (!lr.isEmpty() || dir.length() > 0) {
                parts.add(lr.isEmpty() ? dir.toString() : lr + dir);
                if (!lr.isEmpty()) {
                    parts.add("水平速度 " + c.data1());
                }
                if (dir.length() > 0) {
                    parts.add("垂直速度 " + c.data2());
                }
            }
            if ((code & 0x10) != 0) {
                parts.add("放大，变倍速度 " + c.data3());
            }
            if ((code & 0x20) != 0) {
                parts.add("缩小，变倍速度 " + c.data3());
            }
            return String.join("，", parts);
        }
        return String.format("未知指令 0x%02X", code);
    }

    /** 画面角标（只用 ASCII，服务器上不一定有中文字体），停止时返回 null 不画 */
    static String label(PtzCmd c) {
        int code = c.code();
        if (code == 0) {
            return null;
        }
        if (code == PtzCmd.PRESET_CALL) {
            return "PTZ PRESET " + c.data2();
        }
        if ((code & 0xF0) == 0x40) {
            return (code & 0x03) != 0 ? "PTZ FOCUS" : "PTZ IRIS";
        }
        if ((code & 0xC0) != 0) {
            return null;
        }
        StringBuilder s = new StringBuilder("PTZ");
        if ((code & 0x08) != 0) {
            s.append(" UP");
        }
        if ((code & 0x04) != 0) {
            s.append(" DOWN");
        }
        if ((code & 0x02) != 0) {
            s.append(" LEFT");
        }
        if ((code & 0x01) != 0) {
            s.append(" RIGHT");
        }
        if ((code & 0x10) != 0) {
            s.append(" ZOOM+");
        }
        if ((code & 0x20) != 0) {
            s.append(" ZOOM-");
        }
        return s.toString();
    }
}
