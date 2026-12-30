package trip.application.memory;

import trip.application.agent.ExecutionBudget;
import trip.domain.memory.MemoryPatch;

import java.util.List;
import java.util.Map;

/**
 * 历史偏好提取接口。输入保留原有消息编号，返回待校验的偏好变更。
 */
@FunctionalInterface
public interface MemoryModelGateway {
    /**
     * 摘要调用必须使用所属回合的额度，不能另开请求预算。
     */
    MemoryPatch extract(Map<Integer,String> sources, List<MemoryContextProjector.View> existing,
                        String correction, ExecutionBudget resources) throws Exception;
}
