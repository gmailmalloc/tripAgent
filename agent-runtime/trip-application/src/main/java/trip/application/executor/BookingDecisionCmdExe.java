package trip.application.executor;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.application.workflow.BookingWorkflow;
import trip.client.dto.AgentResult;
import trip.domain.booking.BookingDecision;

/**
 * 只有独立的用户审批入口可调用。
 */
@Component
public class BookingDecisionCmdExe {
    /**
     * 根据本轮工作副本中的报价执行确认或取消。
     */
    @Resource
    private BookingWorkflow booking;

    /**
     * 先处理决定，再把审批结果和问答一起放入待提交快照。
     */
    public AgentResult execute(AgentContext context, String text, BookingDecision decision) {
        return context.finish(text,booking.decide(context,decision));
    }
}
