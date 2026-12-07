package io.github.xiaowuiot.wusim.engine.jt808;

/**
 * 平台指令的应答方式：默认按真终端那样处理，也可以故意回失败、不回、延迟、回自定义报文、断开连接，专测平台的异常处理。
 * 桌面版的「自动应答」页设置它；命令行模拟器用 {@link #DEFAULT}。
 */
public interface ReplyPolicy {

    ReplyPolicy DEFAULT = (phone, msgId) -> Reply.NORMAL;

    /**
     * 收到平台的一条指令（0x8001 / 0x8100 / 0x8004 这类应答不会问）时怎么处理
     */
    Reply decide(String phone, int msgId);

    /** 收到升级包后报的升级结果：0 成功、1 失败、2 取消 */
    default int upgradeResult() {
        return 0;
    }

    enum Kind {
        /** 按模拟器的默认行为处理 */
        NORMAL,
        /** 回 0x0001，结果码用 {@link Reply#result()}（1 失败、2 消息有误、3 不支持） */
        RESULT,
        /** 不回 */
        IGNORE,
        /** 过 {@link Reply#delayMs()} 毫秒再按默认行为处理 */
        DELAY,
        /** 回自定义报文：消息 ID + 消息体，消息体里的 {replySerial} {replyId} 换成这条指令的流水号、消息 ID（4 位十六进制） */
        CUSTOM,
        /** 断开连接（之后按断线重连） */
        DISCONNECT
    }

    record Reply(Kind kind, int result, long delayMs, int customId, String customBody) {

        public static final Reply NORMAL = new Reply(Kind.NORMAL, 0, 0, 0, null);

        public static Reply result(int code) {
            return new Reply(Kind.RESULT, code, 0, 0, null);
        }

        public static Reply ignore() {
            return new Reply(Kind.IGNORE, 0, 0, 0, null);
        }

        public static Reply delay(long ms) {
            return new Reply(Kind.DELAY, 0, ms, 0, null);
        }

        public static Reply custom(int msgId, String bodyHex) {
            return new Reply(Kind.CUSTOM, 0, 0, msgId, bodyHex);
        }

        public static Reply disconnect() {
            return new Reply(Kind.DISCONNECT, 0, 0, 0, null);
        }
    }
}
