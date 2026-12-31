package trip.client.dto;

import lombok.Value;

/**
 * 单个执行节点的公开教学摘要。仅通过本次 SSE 发送，不属于消息、记忆或检查点。
 */
@Value
public class TeachingEvent {
    private String phase;
    private String title;
    private String detail;
}
