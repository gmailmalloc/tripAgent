package trip.application.graph;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import lombok.Value;
import trip.client.json.JsonShape;

import java.util.List;

/**
 * 保存模型已公开的工具调用，不存连接、回调或供应商内部推理。
 */
@Value
public class ActionData implements JsonShape.FieldsOnly {
    /**
     * 模型随工具调用返回的可见文本，用于还原上下文。用户最终答复需单独验收。
     */
    private String text;

    /**
     * 按模型返回顺序保存的工具请求，每项都要配对一个工具回执。
     */
    private List<Call> calls;

    /**
     * 单次工具请求。id 配对回执，name 查找工具，arguments 留给对应业务类型解码。
     */
    @Value
    public static class Call {
        private String id;
        private String name;
        private String arguments;
    }

    /**
     * 将 SDK 消息转换为可存入检查点的动作数据，保留原始参数字符串。
     */
    public static ActionData from(AiMessage ai) {
        return new ActionData(ai.text(), ai.toolExecutionRequests().stream()
                .map(t -> new Call(t.id(), t.name(), t.arguments())).toList());
    }

    /**
     * 重建模型消息，供执行器读取请求或在下一轮上下文中配对工具结果。
     */
    public AiMessage getMessage() {
        if (calls.isEmpty()) return AiMessage.from(text);
        List<ToolExecutionRequest> requests = calls.stream().map(c -> ToolExecutionRequest.builder()
                .id(c.getId()).name(c.getName()).arguments(c.getArguments()).build()).toList();
        return text == null ? AiMessage.from(requests) : AiMessage.from(text, requests);
    }
}
