package trip.domain.memory;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Immutable;

import java.beans.ConstructorProperties;
import java.util.List;

/**
 * 一次意图识别或历史摘要提出的偏好变更集，按模型给出的顺序交给领域服务校验。
 */
@Value
public class MemoryPatch {
    private static final int MAX_OPERATIONS = 16;

    /**
     * 空列表表示本次没有需要写入的偏好。
     */
    private List<MemoryOperation> operations;

    /**
     * 先校验批次大小和元素完整性，再复制列表，确保校验过程中操作顺序不会被外部改变。
     */
    @ConstructorProperties({"operations"})
    public MemoryPatch(List<MemoryOperation> operations) {
        if (operations == null || operations.size() > MAX_OPERATIONS || operations.stream().anyMatch(java.util.Objects::isNull)) {
            throw new BizException("记忆变更需要 operations 数组，每批最多 " + MAX_OPERATIONS + " 条。");
        }
        operations = Immutable.list(operations);
        this.operations = operations;
    }
}
