package trip.application.memory;

import lombok.Value;
import trip.BizException;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ExecutionBudget;
import trip.application.memory.MemoryContextProjector.View;
import trip.client.dto.AgentSnapshot.HistoryMessage;
import trip.client.dto.ConversationSummary;
import trip.client.json.Json;
import trip.domain.conversation.PreferenceService;
import trip.domain.memory.MemoryPatch;
import trip.domain.memory.MemorySnapshot;

import java.util.*;
import java.util.Map.Entry;

/**
 * 只推进连续完成的前缀。未到批量阈值或失败时，未处理片段仍随主请求发送。
 */
public final class HistoryConsolidator {
    /**
     * 从带编号的用户原文提取偏好变更，结果还要通过领域校验。
     */
    private final MemoryModelGateway gateway;

    /**
     * 用于估算原文和已知事实的长度，控制每批摘要的上下文占用。
     */
    private final ContextBudgetManager budget;

    /**
     * 决定是否需要提取、每批取多少条以及失败后的重试时机。
     */
    private final SummaryPolicy policy;

    /**
     * 与当前行程规划共享的执行额度，摘要重试也从中扣减。
     */
    private final ExecutionBudget resources;

    /**
     * 按原始消息编号保留未提取完的片段，意图识别和规划仍可读取。
     */
    private Map<Integer,String> pending=Map.of();

    /**
     * 本轮摘要已失败时暂停继续抽取，避免每次裁剪窗口都重复请求。
     */
    private boolean failed;

    public HistoryConsolidator(MemoryModelGateway gateway, ContextBudgetManager budget, SummaryPolicy policy,
                               ExecutionBudget resources) {
        this.gateway = gateway;
        this.budget = budget;
        this.policy = policy;
        this.resources = resources;
    }
    public Map<Integer,String> getPending() { return pending; }

    /**
     * 保存本轮未完成的片段及失败标记，已提取的事实由会话摘要持有。
     */
    @Value
    public static class Image {
        private Map<Integer,String> pending;
        private boolean failed;
    }
    public Image getImage() { return new Image(pending,failed); }
    public void restore(Image data) { pending=data.getPending(); failed=data.isFailed(); }
    public void reset() { pending=Map.of(); failed=false; }

    /**
     * 整理已退出近期窗口的历史，end 为不包含在内的结束下标。
     * 先找出未覆盖的原文，再按策略逐批提取。只推进连续完成的范围，缺口留给下次处理。
     */
    public ConversationSummary advance(ConversationSummary summary, List<HistoryMessage> rows,
                                       int end, boolean recall) throws InterruptedException {
        if (end < summary.getCoveredMessages() || end > rows.size())
            throw new IllegalArgumentException("无效的历史范围");

        Map<Integer,String> remaining = uncoveredMessages(summary, rows, end);
        while (!remaining.isEmpty()) {
            int start = coveredPrefix(remaining, end);
            if (start > summary.getCoveredMessages()) summary = summary.advance(start, summary.getMemory());
            if (!shouldExtract(summary, remaining, end, recall)) break;

            summary = processBatch(summary, remaining, end);
            if (failed) break;
        }
        return retainPending(summary, remaining, end);
    }

    /**
     * 只处理允许提取的用户消息，跳过已覆盖的证据。来源编号从 1 开始，包含历史中的助手消息位置。
     */
    private Map<Integer,String> uncoveredMessages(ConversationSummary summary, List<HistoryMessage> rows, int end) {
        Map<Integer,String> remaining = new LinkedHashMap<>();
        for (int i = summary.getCoveredMessages(); i < end; i++) {
            HistoryMessage row = rows.get(i);
            if (!"human".equals(row.getRole()) && !"user".equals(row.getRole())) continue;
            if (row.isSkipMemory()) continue;
            MemoryCoverage coverage = MemoryCoverage.inspect(i + 1, row.getContent(), summary.getMemory().getFacts());
            if (!coverage.getRemaining().isBlank()) remaining.put(i + 1, coverage.getRemaining());
        }
        return remaining;
    }

    /**
     * 证据编号从 1 开始，游标只能推进到第一条待处理消息之前。
     */
    private int coveredPrefix(Map<Integer,String> remaining, int end) {
        return remaining.isEmpty() ? end : remaining.keySet().iterator().next() - 1;
    }

    /**
     * 先检查本轮失败和跨轮延迟，再判断是否有待重试批次或已达到摘要阈值。
     */
    private boolean shouldExtract(ConversationSummary summary, Map<Integer,String> remaining, int end, boolean recall) {
        if (failed || end < summary.getDeferUntilMessage()) return false;
        return summary.isRetryPending() || policy.due(remaining, end, recall, budget);
    }

    /**
     * 按原顺序取出一批消息。恢复上次失败的摘要时只取最早的一条，保留原编号。
     */
    private ExtractionBatch nextBatch(Map<Integer,String> remaining, boolean retry) {
        Map<Integer,String> batch = new LinkedHashMap<>();
        for (Entry<Integer,String> source : remaining.entrySet()) {
            if (!batch.isEmpty() && (retry || policy.full(batch, source.getValue(), budget))) break;
            batch.put(source.getKey(), source.getValue());
        }
        return new ExtractionBatch(batch, retry ? "仅处理本条，省略已有事实，最短合法 JSON" : null);
    }

    /**
     * 偏好提取和校验都成功后才移除原文。中断直接上抛，未能完成的批次留待以后重试。
     */
    private ConversationSummary processBatch(ConversationSummary summary, Map<Integer,String> remaining,
                                             int end) throws InterruptedException {
        ExtractionBatch batch = nextBatch(remaining, summary.isRetryPending());
        for (int attempt = 0; attempt < policy.attempts(); attempt++) {
            try {
                MemorySnapshot memory = extractMemory(summary.getMemory(), batch);
                remaining.keySet().removeAll(batch.getSources().keySet());
                return summary.advance(coveredPrefix(remaining, end), memory);
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (BizException error) {
                batch = batch.retryAfter(error);
                if (batch == null) break;
            } catch (Exception unavailable) {
                break;
            }
        }
        failed = true;
        return summary.retry(end, policy.retryDelay());
    }

    /**
     * 选取窗口可容纳的有效偏好，调用模型生成变更，再用本批原文校验并应用。
     */
    private MemorySnapshot extractMemory(MemorySnapshot memory, ExtractionBatch batch) throws Exception {
        List<View> views = MemoryContextProjector.project(memory, policy.contextLimit(batch.getHint() != null, budget),
                budget::estimateTokenCountInText);
        MemoryPatch patch = gateway.extract(batch.getSources(), views, batch.getHint(), resources);
        return PreferenceService.apply(memory, patch, batch.getSources(), true);
    }

    /**
     * 每次尝试都保留原消息编号。只有输入或输出超限时才缩小批次。
     */
    @Value
    private static class ExtractionBatch {
        private Map<Integer,String> sources;
        private String hint;

        /**
         * 按失败类型决定是否缩小批次、携带错误提示重试或停止。配置和整轮额度错误直接上抛。
         */
        ExtractionBatch retryAfter(BizException error) {
            BizException.Kind kind = error.getKind();
            if (kind == BizException.Kind.TURN_LIMIT || kind == BizException.Kind.CONFIGURATION) throw error;
            if (kind == BizException.Kind.OUTPUT_LIMIT || kind == BizException.Kind.INPUT_LIMIT) {
                if (sources.size() == 1) return null;
                Entry<Integer,String> first = sources.entrySet().iterator().next();
                Map<Integer,String> single = new LinkedHashMap<>(Map.of(first.getKey(), first.getValue()));
                return new ExtractionBatch(single, "已缩小批次，仅返回新增信息");
            }
            if (error.getStatus() >= 500) return null;
            return new ExtractionBatch(sources, error.getMessage());
        }
    }

    /**
     * 未完成的原文继续随请求发送。占用超过输入上限一半时终止本轮，避免静默丢弃历史。
     */
    private ConversationSummary retainPending(ConversationSummary summary, Map<Integer,String> remaining, int end) {
        pending = remaining;
        if (remaining.isEmpty()) return summary.advance(end, summary.getMemory());
        if (budget.estimateTokenCountInText(Json.stringify(pending)) > budget.getInputLimit() / 2)
            throw new BizException(502, "历史摘要暂时无法生成，保留了上次成功快照，请稍后重试。");
        return summary;
    }
}
