package trip.application.memory;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.agent.ContextBudgetManager;
import trip.application.config.AgentSettings;
import trip.client.json.Json;

import java.util.Map;

/**
 * 控制记忆提取的触发时机和批次大小，具体的提取进度保存在 {@link HistoryConsolidator}。
 */
@Component
public class SummaryPolicy {
    @Resource
    private AgentSettings settings;

    /**
     * 用户主动回忆时直接触发。平时按待处理条数、最早消息距窗口的条数或原文 Token 数判断。
     */
    public boolean due(Map<Integer,String> sources, int end, boolean recall, ContextBudgetManager budget) {
        if (sources.isEmpty()) return false;
        int first = sources.keySet().iterator().next();
        return recall || sources.size() >= settings.getSummaryBatch()
                || end - first >= settings.getSummaryAge()
                || budget.estimateTokenCountInText(Json.stringify(sources)) >= Math.min(settings.getSummaryTokens(), budget.getSummary());
    }

    /**
     * 在加入下一条原文前检查条数和 Token 限制，保留完整消息作为证据。
     */
    boolean full(Map<Integer,String> batch, String next, ContextBudgetManager budget) {
        return batch.size() >= settings.getSummaryBatch()
                || budget.estimateTokenCountInText(Json.stringify(batch)) + budget.estimateTokenCountInText(next)
                > settings.getSummaryTokens();
    }

    /**
     * 重试时收紧已有偏好的占用上限，为待提取的原文和纠错提示留出空间。
     */
    int contextLimit(boolean retry, ContextBudgetManager budget) {
        return retry ? Math.min(settings.getRetryContext(), budget.getSummary()) : budget.getSummary();
    }

    int attempts() { return settings.getSummaryAttempts(); }

    /**
     * 摘要推迟多少条消息后再试。单次模型请求的故障重试另由 ModelInvoker 按时间控制。
     */
    int retryDelay() { return settings.getSummaryDelay(); }
}
