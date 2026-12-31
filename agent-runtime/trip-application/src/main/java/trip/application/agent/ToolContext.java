package trip.application.agent;

import dev.langchain4j.data.message.*;
import lombok.Value;
import trip.application.graph.ActionData;
import trip.application.tool.ToolExecutor.Outcome;
import java.util.*;

/**
 * 一条 AI 消息与所有对应工具回执一起裁剪和恢复，避免出现孤立的调用 ID。
 */
final class ToolContext {
    /**
     * 模型发出的整批动作与按请求顺序排列的回执，是上下文裁剪的最小单位。
     */
    @Value
    static class Batch {
        private ActionData action;
        private List<String> observations;
        private int tokens;

        /**
         * 按原请求恢复工具回执的 ID 和名称，保证下一次模型请求中的消息配对。
         */
        void appendTo(List<ChatMessage> target) {
            AiMessage message = action.getMessage();
            target.add(message);
            for (int i = 0; i < observations.size(); i++)
                target.add(ToolExecutionResultMessage.from(message.toolExecutionRequests().get(i), observations.get(i)));
        }
    }
    @Value
    static class Image {
        private List<Batch> batches;
        private Map<String,Integer> completed;
    }

    private final ContextBudgetManager budget;

    /**
     * 按执行顺序保留的近期批次，队尾是下一步规划需要的最新结果。
     */
    private final Deque<Batch> batches = new ArrayDeque<>();

    /**
     * 本轮各工具未被拒绝的回执数，裁剪历史批次时仍保留累计值。
     */
    private final Map<String,Integer> completed = new LinkedHashMap<>();

    /**
     * 当前保留批次的估算 Token 数，只用于控制请求窗口大小。
     */
    private int tokens;

    ToolContext(ContextBudgetManager budget) { this.budget = budget; }

    /**
     * 记录整批消息并按预算移除旧批次，至少保留最近一次调用及其回执。
     */
    void record(AiMessage assistant, List<Outcome<?>> results) {
        List<ChatMessage> messages = collectMessages(assistant, results);
        int cost = budget.estimateTokenCountInMessages(messages);
        batches.addLast(new Batch(ActionData.from(assistant), results.stream().map(r -> r.getMessage().text()).toList(), cost));
        tokens += cost;
        while (tokens > budget.getTools() && batches.size() > 1) dropOldest();
    }

    /**
     * 按数量和 ID 核对回执顺序，并累计各工具完成次数。
     */
    private List<ChatMessage> collectMessages(AiMessage assistant, List<Outcome<?>> results) {
        if (assistant.toolExecutionRequests().size() != results.size()) throw new IllegalArgumentException("工具响应数量不匹配");
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(assistant);
        for (int i = 0; i < results.size(); i++) {
            Outcome<?> result = results.get(i);
            if (!assistant.toolExecutionRequests().get(i).id().equals(result.getMessage().id()))
                throw new IllegalArgumentException("工具响应顺序不匹配");
            if (!result.isRejected()) completed.merge(result.getMessage().toolName(), 1, Integer::sum);
            messages.add(result.getMessage());
        }
        return messages;
    }

    /**
     * 调用和回执必须成对移除。混合批次中的其他查询结果仍由候选集和只读缓存保留。
     */
    void discardBatchesContaining(String tool) {
        batches.removeIf(batch -> batch.getAction().getCalls().stream().anyMatch(call -> tool.equals(call.getName())));
        completed.remove(tool);
        tokens = batches.stream().mapToInt(Batch::getTokens).sum();
    }

    boolean dropOldest() {
        if (batches.size()<2) return false;
        tokens -= batches.removeFirst().getTokens();
        return true;
    }

    /**
     * 只依据实际留在模型窗口内的完整回执去重。仅凭累计执行次数无法判断回执是否已被裁剪。
     */
    boolean containsReceipt(String payload) {
        return batches.stream().anyMatch(batch -> batch.getObservations().contains(payload));
    }

    void appendTo(List<ChatMessage> target) { batches.forEach(b -> b.appendTo(target)); }
    Map<String,Integer> completed() { return Collections.unmodifiableMap(completed); }
    Image getImage() { return new Image(List.copyOf(batches), new LinkedHashMap<>(completed)); }

    /**
     * 从检查点还原批次和累计次数，再根据仍保留的批次重算窗口占用。
     */
    void restore(Image image) {
        batches.addAll(image.getBatches());
        completed.putAll(image.getCompleted());
        tokens = batches.stream().mapToInt(Batch::getTokens).sum();
    }
}
