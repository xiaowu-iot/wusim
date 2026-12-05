package io.github.xiaowuiot.wusim.core.http;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;

/**
 * 界面的 WebSocket 连接：内核往界面推状态、日志、更新进度；界面发 ping 就回 pong。
 */
final class WsHandler extends SimpleChannelInboundHandler<WebSocketFrame> {

    private final CoreServer server;

    WsHandler(CoreServer server) {
        this.server = server;
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof WebSocketServerProtocolHandler.HandshakeComplete) {
            server.clientJoined(ctx.channel());
            ctx.writeAndFlush(new TextWebSocketFrame("{\"type\":\"hello\"}"));
        }
        super.userEventTriggered(ctx, evt);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) {
        if (frame instanceof TextWebSocketFrame t && t.text().contains("\"ping\"")) {
            ctx.writeAndFlush(new TextWebSocketFrame("{\"type\":\"pong\",\"time\":" + System.currentTimeMillis() + "}"));
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        ctx.close();
    }
}
