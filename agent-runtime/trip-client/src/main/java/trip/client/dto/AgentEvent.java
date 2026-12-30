package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Value;

/**
 * Agent 执行中向调用方发送的事件。完整结果另由 {@link AgentResult} 返回。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Value
public class AgentEvent {
    private Kind type;
    private String text;

    /**
     * 分别表示进度提示、追加一段文本和清空已累积的临时文本。
     */
    public enum Kind {
        PROGRESS, DELTA, CLEAR;

        @JsonValue public String getCode() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    public static AgentEvent progress(String text) { return new AgentEvent(Kind.PROGRESS, text); }
    public static AgentEvent delta(String text) { return new AgentEvent(Kind.DELTA, text); }

    /**
     * 生成清空事件，调用方只需根据类型处理，无需读取文本。
     */
    public static AgentEvent clear() { return new AgentEvent(Kind.CLEAR, null); }
}
