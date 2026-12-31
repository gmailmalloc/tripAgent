package trip.application.graph;

import trip.application.intent.IntentProposal;
import trip.application.routing.ExecutionDecision;
import trip.client.dto.ExecutionStep;
import trip.client.dto.TeachingEvent;
import trip.domain.trip.TripChanges;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 每次观察独立订阅已经保存的图节点。只投影公开信息，不把原文证据、模型正文、
 * 工具参数、运行编号或整份工作副本发送给浏览器。
 */
public final class TeachingObserver implements GraphRun.Observer {
    private final Consumer<TeachingEvent> output;
    private int seenSteps = -1;

    private TeachingObserver(Consumer<TeachingEvent> output) {
        this.output = output;
    }

    /**
     * 复用原执行、预算和取消标志。原观察器仍可用于故障注入，教学输出失败不改变执行结果。
     */
    public static GraphRun attach(GraphRun run, Consumer<TeachingEvent> output) {
        if (output == null) return run;
        TeachingObserver teaching = new TeachingObserver(output);
        return run.observing((node, state) -> {
            run.getObserver().saved(node, state);
            try {
                teaching.saved(node, state);
            } catch (RuntimeException ignored) {
                /*
                 * 教学视图不可用时仍允许原流程继续，不能重试已执行的动作。
                 */
            }
        });
    }

    @Override
    public void saved(String node, TravelState state) {
        if (node == null || node.startsWith("__")) return;
        TurnFrame frame = state.getFrame();
        switch (node) {
            case "intent":
                emit(node, "模型提案", proposal(frame.proposal));
                break;
            case "route":
                ExecutionDecision route = frame.workflow != null ? frame.workflow : frame.draft.getDecision();
                emit(node, "程序校验与授权", permission(route));
                break;
            case "model":
                emit(node, "自主决策 · " + frame.decisions, action(frame, state.getNext()));
                break;
            case "tools":
                receipts(node, frame.draft.getSteps());
                if (frame.reply != null)
                    emit(node, "程序验收", "按本轮执行结果收尾，停止原因 " + frame.resources.getStop());
                break;
            case "workflow":
            case "query":
                emit(node, "固定流程", String.valueOf(frame.draft.getDecision().getWorkflow()));
                break;
            case "clarify":
                emit(node, "需要澄清", "未开放规划工具，等待用户补充或确认条件。");
                break;
            case "finish":
                emit(node, "本轮计算结束", "停止原因 " + frame.resources.getStop()
                        + " · 模型请求 " + frame.resources.getRequests() + " 次，等待会话提交。");
                break;
            default:
                break;
        }
        if (frame.draft != null) seenSteps = frame.draft.getSteps().size();
    }

    private String proposal(IntentProposal proposal) {
        if (proposal == null) return "提案未通过解析";
        TripChanges patch = proposal.getChanges();
        StringBuilder detail = new StringBuilder(String.valueOf(proposal.getType()));
        if (patch != null && patch.getQty() != null) detail.append(" · ").append(patch.getQty()).append(" 人");
        if (patch != null && patch.getBudget() != null) detail.append(" · 预算 ").append(patch.getBudget()).append(" 元");
        if (patch != null && patch.getTicketName() != null) detail.append(" · 直接指定门票");
        if (!proposal.getAlternatives().isEmpty()) detail.append(" · 备选 ").append(proposal.getAlternatives());
        return detail.toString();
    }

    private String permission(ExecutionDecision decision) {
        if (decision == null) return "提案未通过，请模型重新提取。";
        if (decision.getMode() == ExecutionDecision.Mode.CLARIFY)
            return "CLARIFY · 当前条件不足以执行该提案，未授权工具。";
        IntentProposal approved = decision.getIntent().getRequest();
        String rule = "";
        if (approved.getAlternatives().contains(IntentProposal.Adjust.TICKET))
            rule += " · 原票不足且目标已核准才可换票";
        if (approved.getAlternatives().contains(IntentProposal.Adjust.HOTEL_TIER))
            rule += " · 首选超预算才可改档";
        String tools = decision.getAllowedTools().stream().sorted().collect(Collectors.joining("、"));
        return decision.getMode() + rule + (tools.isEmpty() ? " · 无可用工具" : " · " + tools);
    }

    private String action(TurnFrame frame, String next) {
        if (frame.action == null)
            return "MODEL".equals(next) ? "结果尚未通过验收，继续规划。" : "进入结果交付。";
        return frame.action.getCalls().stream().map(call ->
                frame.draft.getDecision().getAllowedTools().contains(call.getName()) ? call.getName() : "未授权工具")
                .collect(Collectors.joining("、"));
    }

    /**
     * 只展示刚合并的业务回执。恢复后若没有前一个节点的基线，明确提示回执来自检查点。
     */
    private void receipts(String node, List<ExecutionStep> steps) {
        int start = Math.max(0, seenSteps);
        if (seenSteps < 0) emit(node, "恢复执行", "以下包含恢复点已有的公开记录。");
        if (start >= steps.size()) emit(node, "工具执行", "没有新增公开回执。");
        for (int index = start; index < steps.size(); index++) {
            ExecutionStep step = steps.get(index);
            emit(node, step.getLabel(), step.getResult());
        }
    }

    private void emit(String node, String title, String detail) {
        output.accept(new TeachingEvent(node, title, detail));
    }
}
