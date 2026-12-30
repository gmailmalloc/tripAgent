package trip.application.executor;

import trip.application.graph.GraphRun;
import trip.client.api.TripChatService;
import trip.client.dto.AgentEvent;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;

import java.util.function.Consumer;

/**
 * 旅行对话执行器。沿用 {@link TripChatService} 的消息和报价审批入口，
 * 为会话服务提供携带执行图检查点的消息处理入口。结果由调用方提交。
 */
@FunctionalInterface
public interface TripChatExecutor extends TripChatService {

    /**
     * 按当前会话快照执行一条普通消息。{@link ChatCmdExe} 使用 run 新建或恢复执行图。
     * 无需检查点的实现沿用普通对话入口，不传入报价审批决定。
     */
    default AgentResult handleRun(GraphRun run, AgentSnapshot snapshot, String text, Consumer<AgentEvent> emit)
            throws Exception {
        return handle(snapshot, text, null, emit);
    }
}
