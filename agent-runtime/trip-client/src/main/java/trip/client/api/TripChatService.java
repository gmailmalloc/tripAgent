package trip.client.api;

import trip.client.dto.AgentResult;
import trip.client.dto.ChatCmd;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.AgentEvent;

import trip.domain.booking.BookingDecision;

import java.util.function.Consumer;

/**
 * 一次 Java 对话调用的入口。调用方提供起始快照并接收实时事件，完整结果返回后再决定何时提交。
 */
@FunctionalInterface
public interface TripChatService {
    /**
     * 将命令中的快照、输入和可选审批决定交给本轮处理器。
     */
    default AgentResult execute(ChatCmd cmd, Consumer<AgentEvent> emit) throws Exception {
        return handle(cmd.getSnapshot(), cmd.getText(), cmd.getDecision(), emit);
    }

    /**
     * 普通消息触发 Agent 执行，显式审批决定走独立预订流程。返回值包含本轮结束后的快照。
     */
    AgentResult handle(AgentSnapshot snapshot, String text, BookingDecision decision,
                       Consumer<AgentEvent> emit) throws Exception;
}
