package dev.aidiffviewer;

import com.intellij.openapi.util.text.StringUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import org.jetbrains.ide.HttpRequestHandler;
import org.jetbrains.io.Responses;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Answers http://localhost:63342/ai-diff-viewer/<id>. */
public final class ReviewLinkHandler extends HttpRequestHandler {
  private static final String PREFIX = "/ai-diff-viewer/";

  @Override
  public boolean isSupported(FullHttpRequest request) {
    return request.method() == HttpMethod.GET && request.uri().startsWith(PREFIX);
  }

  @Override
  public boolean process(QueryStringDecoder url, FullHttpRequest request, ChannelHandlerContext context) {
    Map<String, String> query = new HashMap<>();
    url.parameters().forEach((name, values) -> query.put(name, values.getFirst()));
    HttpResponseStatus status = HttpResponseStatus.OK;
    String message = "Opened in " + App.name() + ". You can close this tab.";
    try {
      ReviewLinks.open(url.path().substring(PREFIX.length()), query);
    } catch (Exception e) {
      status = HttpResponseStatus.NOT_FOUND;
      message = String.valueOf(e.getMessage());
    }
    String page = "<!doctype html><meta charset=utf-8><title>AI Diff Viewer</title><body style='font:15px system-ui;padding:2em'>"
        + StringUtil.escapeXmlEntities(message) + (status == HttpResponseStatus.OK ? "<script>window.close()</script>" : "");
    var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.copiedBuffer(page, StandardCharsets.UTF_8));
    response.headers().set("Content-Type", "text/html; charset=utf-8");
    Responses.send(response, context.channel(), request);
    return true;
  }
}
