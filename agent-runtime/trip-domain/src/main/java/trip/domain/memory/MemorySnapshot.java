package trip.domain.memory;

import lombok.Value;
import trip.domain.shared.Immutable;

import java.beans.ConstructorProperties;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 归属于当前会话。保留撤销版本，旧消息晚到也不能重新激活它。
 */
@Value
public class MemorySnapshot {
    /**
     * 整份记忆的版本，一批操作实际改变事实时只增加一次。
     */
    private long version;

    /**
     * 会话中各条偏好的当前状态，包含已撤回记录，投放到模型上下文时再筛选。
     */
    private List<MemoryFact> facts;

    public static final MemorySnapshot EMPTY = new MemorySnapshot(0, Collections.emptyList());

    @ConstructorProperties({"version", "facts"})
    public MemorySnapshot(long version, List<MemoryFact> facts) {
        facts = Immutable.list(facts == null ? Collections.emptyList() : facts);
        this.version = version;
        this.facts = facts;
    }

    /**
     * 在当前业务支持的选项中，按证据来源选出最近声明且仍有效的偏好。
     */
    public String latestMatchingValue(Collection<String> supported) {
        return facts.stream().filter(MemoryFact::isActive)
                .filter(fact -> supported.contains(fact.getValue()))
                .max(Comparator.comparingInt(MemoryFact::getSource))
                .map(MemoryFact::getValue).orElse(null);
    }
}
