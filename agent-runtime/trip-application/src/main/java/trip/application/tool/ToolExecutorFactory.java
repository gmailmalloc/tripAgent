package trip.application.tool;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.domain.gateway.TravelGateway;

/**
 * 工厂可跨会话共享，执行器只绑定调用方传入的本轮状态。
 */
@Component
public class ToolExecutorFactory {
    /**
     * 提供模拟酒店、景点、门票和饭店查询的业务接口。
     */
    @Resource
    private TravelGateway suppliers;

    /**
     * 负责调度各会话的只读批次，具体结果由每轮执行器分别合并。
     */
    @Resource
    private ReadBatch readBatch;

    /**
     * 每次按传入的工作副本绑定工具实例，共享查询接口和只读线程池。
     */
    public ToolExecutor create(AgentContext context) {
        return new ToolExecutor(context, suppliers, readBatch);
    }
}
