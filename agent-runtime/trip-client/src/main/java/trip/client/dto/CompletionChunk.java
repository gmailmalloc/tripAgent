package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import lombok.Value;
import trip.client.json.ChatJson;

import java.beans.ConstructorProperties;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 完整响应和流式分片共用的公开字段，忽略模型推理内容等网关扩展字段。
 */
@Value
@JsonIgnoreProperties(ignoreUnknown = true)
public class CompletionChunk {
    /**
     * 模型返回的候选。仅提供用量的流式分片可使用空列表。
     */
    private List<Choice> choices;

    /**
     * 可选的供应商用量，缺失时由模型调用层估算本次消耗。
     */
    @JsonDeserialize(using = ChatJson.OptionalUsage.class)
    private Usage usage;

    /**
     * 将供应商错误字段转换为标记，避免向上层传递原始错误内容。
     */
    @JsonDeserialize(using = ChatJson.ErrorFlag.class)
    private Boolean error;

    @ConstructorProperties({"choices", "usage", "error"})
    public CompletionChunk(List<Choice> choices, Usage usage, Boolean error) {
        this.choices = choices == null ? null : Collections.unmodifiableList(new ArrayList<>(choices));
        this.usage = usage;
        this.error = error;
    }

    @Value
    public static class Usage {
        private int promptTokens;
        private int completionTokens;

        /**
         * 网关未提供推理用量时保留空值，不能当成零。该数已经包含在输出总数里。
         */
        private Integer reasoningTokens;
    }

    /**
     * 同一候选在完整响应中使用 message，在流式分片中使用 delta。
     */
    @Value
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Choice {
        /**
         * 结束原因决定响应能否交付，输出截断和输入超窗需要分别处理。
         */
        private String finishReason;
        private Part message;
        private Part delta;
    }

    /**
     * 一个候选的正文和工具调用内容，流式返回时可能只有其中一部分。
     */
    @Value
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Part {
        private String content;
        private List<CallDelta> toolCalls;

        @ConstructorProperties({"content", "toolCalls"})
        public Part(String content, List<CallDelta> toolCalls) {
            this.content = content;
            this.toolCalls = toolCalls == null ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(toolCalls));
        }
    }

    /**
     * 一次工具调用的增量信息，后续分片可以只携带参数。
     */
    @Value
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class CallDelta {
        /**
         * 用于区分同一响应中交错到达的多次调用，与回执配对使用的调用编号不同。
         */
        private Integer index;

        /**
         * 模型为本次调用分配的编号，工具返回时必须原样带回。
         */
        private String id;
        private FunctionDelta function;
    }

    @Value
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class FunctionDelta {
        private String name;

        /**
         * 可能只是参数字符串的一部分，需等同一调用的全部分片拼接后再解码。
         */
        @JsonDeserialize(using = ChatJson.Arguments.class)
        private String arguments;
    }
}
