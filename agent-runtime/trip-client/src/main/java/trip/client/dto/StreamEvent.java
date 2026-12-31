package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Value;
import lombok.AllArgsConstructor;

/**
 * SSE 文本事件。清空事件不携带 text，完成事件另带会话视图。
 */
@Value
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class StreamEvent {
    /**
     * 流中事件的类型，供浏览器区分进度、文本增量、清空和错误提示。
     */
    private String type;

    /**
     * 本次要展示的内容。清空事件只发送类型。
     */
    private String text;
    private TeachingEvent observation;

    public StreamEvent(String type, String text) {
        this(type, text, null);
    }
}
