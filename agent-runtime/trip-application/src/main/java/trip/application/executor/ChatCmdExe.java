package trip.application.executor;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import trip.BizException;
import trip.application.agent.AgentContext;
import trip.application.agent.ExecutionBudgetFactory;
import trip.application.graph.GraphRun;
import trip.application.graph.TravelGraphRunner;
import trip.client.dto.*;
import trip.domain.booking.BookingDecision;
import trip.domain.planning.TravelPolicy;

import java.util.function.Consumer;

/**
 * 普通消息进入执行图，独立的用户确认和取消始终绕开模型和图恢复。
 */
@Service("chatService")
public class ChatCmdExe implements TripChatExecutor {
    /**
     * 普通消息交给执行图。新任务和恢复任务共用同一条处理路径。
     */
    @Resource
    private TravelGraphRunner graph;

    /**
     * 本轮查价与确认共用的模拟供应规则。
     */
    @Resource
    private TravelPolicy policy;

    /**
     * 独立审批也需要工作副本，但不继承规划任务的调用额度。
     */
    @Resource
    private ExecutionBudgetFactory budgets;

    /**
     * 审批入口只接受带报价编号的用户决定。
     */
    @Resource
    private BookingDecisionCmdExe booking;

    /**
     * 本地调用入口。显式审批直接处理，普通文本创建使用内存检查点的临时任务。
     * 网页对话由会话服务传入可恢复的运行记录，直接调用 {@link #handleRun}。
     */
    @Override public AgentResult handle(AgentSnapshot snapshot, String text, BookingDecision decision,
                                        Consumer<AgentEvent> emit) throws Exception {
        if (decision != null) {
            AgentContext context = new AgentContext(policy, snapshot, emit, budgets.create(null));
            return booking.execute(context, text, decision);
        }
        return handleRun(GraphRun.transientRun(),snapshot,text,emit);
    }

    /**
     * 待确认报价会锁定当前方案，必须先确认或取消，才能启动下一轮对话。
     */
    @Override public AgentResult handleRun(GraphRun run, AgentSnapshot snapshot, String text,
                                           Consumer<AgentEvent> emit) throws Exception {
        if (snapshot.getPending()!=null) throw new BizException(409,"请先确认或取消当前报价。");
        return graph.run(run,snapshot,text,emit);
    }
}
