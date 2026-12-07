package io.github.xiaowuiot.wusim.core.http;

import io.github.xiaowuiot.wusim.core.Core;
import io.github.xiaowuiot.wusim.core.CoreOptions;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 分发 HTTP 请求：/ws 交给 WebSocket，/api/ 走接口，其他当前端文件。
 */
final class HttpHandler extends SimpleChannelInboundHandler<FullHttpRequest> {

    private final CoreOptions opt;
    private final ApiRoutes api;
    private final StaticFiles files;

    HttpHandler(CoreOptions opt, ApiRoutes api, StaticFiles files) {
        this.opt = opt;
        this.api = api;
        this.files = files;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest req) {
        if (!req.decoderResult().isSuccess()) {
            send(ctx, req, HttpResponseStatus.BAD_REQUEST, "text/plain", "bad request");
            return;
        }
        if (opt.loopbackOnly() && !hostAllowed(req.headers().get(HttpHeaderNames.HOST))) {
            // 防 DNS 重绑定：只认 127.0.0.1 / localhost
            send(ctx, req, HttpResponseStatus.FORBIDDEN, "text/plain", "forbidden host");
            return;
        }
        QueryStringDecoder q = new QueryStringDecoder(req.uri());
        String path = q.path();
        if (path.equals("/ws")) {
            if (!tokenOk(req, q)) {
                send(ctx, req, HttpResponseStatus.UNAUTHORIZED, "text/plain", "unauthorized");
                return;
            }
            ctx.fireChannelRead(req.retain());
            return;
        }
        if (path.startsWith("/api/")) {
            if (!tokenOk(req, q)) {
                send(ctx, req, HttpResponseStatus.UNAUTHORIZED, "application/json", "{\"error\":\"unauthorized\"}");
                return;
            }
            ApiRoutes.Result r;
            try {
                r = api.handle(req.method().name(), path, q.parameters(), req.content().toString(StandardCharsets.UTF_8));
            } catch (ApiRoutes.ApiException e) {
                r = ApiRoutes.Result.error(e.status, e.getMessage());
            } catch (IllegalArgumentException | IllegalStateException e) {
                // 参数不对、状态不允许：直接把原因给界面
                r = ApiRoutes.Result.error(400, e.getMessage());
            } catch (Exception e) {
                Core.log("接口出错 " + path + "：" + e);
                r = ApiRoutes.Result.error(500, String.valueOf(e.getMessage()));
            }
            send(ctx, req, HttpResponseStatus.valueOf(r.status()), "application/json; charset=utf-8", r.body());
            return;
        }
        StaticFiles.File f = files.get(path);
        if (f == null) {
            send(ctx, req, HttpResponseStatus.NOT_FOUND, "text/plain", "not found");
            return;
        }
        FullHttpResponse res = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer(f.bytes()));
        res.headers().set(HttpHeaderNames.CONTENT_TYPE, f.contentType());
        res.headers().set(HttpHeaderNames.CACHE_CONTROL, f.immutable() ? "public, max-age=31536000, immutable" : "no-cache");
        res.headers().set("X-Content-Type-Options", "nosniff");
        write(ctx, req, res);
    }

    private boolean hostAllowed(String host) {
        if (host == null) {
            return false;
        }
        String h = host.toLowerCase();
        return h.startsWith("127.0.0.1:") || h.startsWith("localhost:") || h.equals("127.0.0.1") || h.equals("localhost");
    }

    private boolean tokenOk(FullHttpRequest req, QueryStringDecoder q) {
        String t = req.headers().get("X-Wusim-Token");
        if (t == null) {
            List<String> v = q.parameters().get("token");
            t = v == null || v.isEmpty() ? null : v.get(0);
        }
        return t != null && MessageDigest.isEqual(t.getBytes(StandardCharsets.UTF_8), opt.token.getBytes(StandardCharsets.UTF_8));
    }

    static void send(ChannelHandlerContext ctx, FullHttpRequest req, HttpResponseStatus status, String type, String body) {
        ByteBuf buf = Unpooled.copiedBuffer(body, StandardCharsets.UTF_8);
        FullHttpResponse res = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, buf);
        res.headers().set(HttpHeaderNames.CONTENT_TYPE, type);
        res.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
        write(ctx, req, res);
    }

    private static void write(ChannelHandlerContext ctx, FullHttpRequest req, FullHttpResponse res) {
        HttpUtil.setContentLength(res, res.content().readableBytes());
        boolean keepAlive = HttpUtil.isKeepAlive(req);
        HttpUtil.setKeepAlive(res, keepAlive);
        var f = ctx.writeAndFlush(res);
        if (!keepAlive) {
            f.addListener(ChannelFutureListener.CLOSE);
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        ctx.close();
    }
}
