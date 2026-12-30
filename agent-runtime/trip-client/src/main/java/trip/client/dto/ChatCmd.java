package trip.client.dto;

import lombok.Value;
import trip.domain.booking.BookingDecision;

/**
 * 对外 Java 调用契约。Web 入口从服务端会话取得快照，不接受浏览器上传快照。
 */
@Value
public class ChatCmd {
    /**
     * 本轮开始前的会话状态，由 Java 调用方提供。
     */
    private AgentSnapshot snapshot;
    private String text;

    /**
     * 仅在用户明确确认或取消报价时提供。普通对话通过文本进入执行图。
     */
    private BookingDecision decision;
}
