package trip.client.json;

import trip.client.dto.SessionRequest;
import trip.client.dto.WebResponse.Failure;

import java.io.IOException;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * 保留 HTTP 和 SSE 的编码与异常契约，让适配层处理状态码和连接中断。
 */
public final class WebJson {
    private WebJson() {}

    /**
     * 按会话写请求契约解析 HTTP 请求体，类型错误由控制器转换为客户端提示。
     */
    public static SessionRequest readRequest(byte[] bytes) throws IOException {
        return Json.MAPPER.readValue(bytes, SessionRequest.class);
    }

    /**
     * 把一次事件编码为 UTF-8 的 SSE 数据帧，使用空行标记该帧结束。
     */
    public static byte[] event(Object payload) throws IOException {
        return ("data: " + Json.MAPPER.writeValueAsString(payload) + "\n\n").getBytes(UTF_8);
    }

    /**
     * 请求尚未进入控制器时，过滤器也能返回与网页接口一致的错误结构。
     */
    public static byte[] error(String message) throws IOException {
        return Json.MAPPER.writeValueAsBytes(new Failure(message));
    }
}
