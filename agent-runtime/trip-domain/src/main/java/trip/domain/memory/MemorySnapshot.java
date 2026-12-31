package trip.domain.memory;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Immutable;

import java.beans.ConstructorProperties;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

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

    public String latestMatchingValue(Collection<String> supported) {
        return rememberedTaste("", supported);
    }

    /**
     * 只读取相关主体的有效口味事实，多个主体存在冲突时交由用户澄清。
     */
    public String rememberedTaste(String text, Collection<String> supported) {
        Set<String> named = new LinkedHashSet<>();
        for (MemoryFact fact : facts) {
            if (text.contains(fact.getSubject())) named.add(fact.getSubject());
        }
        Set<String> values = new LinkedHashSet<>();
        for (MemoryFact fact : facts) {
            if (!fact.isActive() || !"口味".equals(fact.getKey())) continue;
            if (!named.isEmpty() && !named.contains(fact.getSubject())) continue;
            if (supported.contains(fact.getValue())) values.add(fact.getValue());
        }
        return singleTaste(values);
    }

    private String singleTaste(Set<String> values) {
        if (values.size() > 1) throw BizException.clarification("存在不同的口味偏好，请明确要按谁的口味推荐。");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
