package trip.application.executor;

import trip.client.dto.AgentEvent;
import trip.application.graph.GraphRun;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.domain.booking.BookingDecision;

import java.util.function.Consumer;

/**
 *  应用内的单回合用例。应用层传入当前会话快照，调用方决定何时提交结果。
 **/
@FunctionalInterface
public interface ChatTurnHandler {
    /** 基于已提交的快照处理一条输入，emit 只负责向调用方传递本轮事件。 */
    AgentResult handle(AgentSnapshot snapshot, String text, BookingDecision decision,
                       Consumer<AgentEvent> emit) throws Exception;

    /** 支持检查点的实现可复用 run。默认实现按普通文本处理，便于接入无持久化的处理器。 */
    default AgentResult handleRun(GraphRun run, AgentSnapshot snapshot, String text, Consumer<AgentEvent> emit)
            throws Exception {
        return handle(snapshot,text,null,emit);
    }
}
