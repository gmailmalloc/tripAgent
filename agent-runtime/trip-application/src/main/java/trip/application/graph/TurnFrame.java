package trip.application.graph;

import trip.application.agent.AgentContext;
import trip.application.agent.ContextManager;
import trip.application.agent.ExecutionBudget;
import trip.application.intent.IntentProposal;
import trip.application.intent.ValidatedIntent;
import trip.application.routing.ExecutionDecision;
import trip.client.dto.AgentResult;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 单回合的可恢复数据。历史问答从原会话的相同版本读取，避免每个节点重存完整聊天记录。
 */
public final class TurnFrame {
    /**
     * 更早的未完成草稿没有字段授权和候选验收记录，不能复用其动作和正文。
     */
    public static final int CURRENT_SCHEMA = 4;
    public int schema = CURRENT_SCHEMA;

    /**
     * 运行记录的编号。多次恢复同一任务时保持不变。
     */
    public String runId;
    public String sessionId;

    /**
     * 本轮开始时的会话版本，恢复时用它验证历史消息仍然匹配。
     */
    public long version;

    /**
     * 触发任务的用户原文，恢复时必须与原请求一致。
     */
    public String text;

    /**
     * 产生本轮决策的模型名称。
     */
    public String model;

    /**
     * 截至该节点已使用的时间、模型请求、Token 和工具额度。
     */
    public ExecutionBudget.Image resources;

    /**
     * 本轮业务工作副本的快照，包含已执行的工具结果和候选方案。
     */
    public AgentContext.Image draft;

    /**
     * 本轮上下文的快照，保存消息窗口位置、待摘要片段和工具回执。
     */
    public ContextManager.Image memory;

    /**
     * 模型刚提出、等待 ROUTE 节点校验的意图。
     */
    public IntentProposal proposal;

    /**
     * 无法继续抽取意图时保留的澄清结果，优先于未通过的提案。
     */
    public ValidatedIntent clarification;

    /**
     * 下一次意图抽取使用的纠错提示，与规划阶段的验收反馈分别保存。
     */
    public String correction;

    /**
     * 非自主规划路径等待执行的决定，由对应节点接收后清空。
     */
    public ExecutionDecision workflow;

    /**
     * 本轮已经尝试的意图抽取次数，包括无效输出。
     */
    public int intentAttempts;

    /**
     * 已完成的 MODEL 节点决策次数，与包含摘要和重试在内的模型请求次数分开计算。
     */
    public int decisions;

    /**
     * 本轮已接收的工具调用编号。恢复后继续用它检查重复请求。
     */
    public Set<String> callIds = new LinkedHashSet<>();

    /**
     * 已决策但尚未完成的工具批次，成功执行后清空。
     */
    public ActionData action;

    /**
     * 准备交给 FINISH 节点的用户答复。
     */
    public String reply;

    /**
     * 已完成计算、可直接提交的整轮结果。恢复时可据此跳过模型和工具。
     */
    public AgentResult result;
}
