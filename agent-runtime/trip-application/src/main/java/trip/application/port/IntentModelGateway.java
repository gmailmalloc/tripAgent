package trip.application.port;

import trip.application.agent.ExecutionBudget;
import trip.application.intent.IntentProposal;

/**
 * 意图识别的模型接口，输入为系统指令和本轮上下文，输出为待校验的意图提案。
 */
@FunctionalInterface
public interface IntentModelGateway {
    /**
     * 使用本轮共享额度完成一次提取，后续授权校验和路由由应用层执行。
     */
    IntentProposal recognize(String instructions, String input, boolean correction, ExecutionBudget run) throws Exception;
}
