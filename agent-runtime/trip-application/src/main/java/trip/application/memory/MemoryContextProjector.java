package trip.application.memory;

import lombok.Value;
import trip.client.json.Json;
import trip.domain.memory.MemoryFact;
import trip.domain.memory.MemorySnapshot;

import java.util.*;
import java.util.function.ToIntFunction;

/**
 * 保留可更新的事实编号和版本，不向模型发送已撤回的记忆。
 */
public final class MemoryContextProjector {
    private MemoryContextProjector() {}

    /**
     * 发给模型的精简偏好，保留事实编号和版本，便于后续修改或撤回。
     */
    @Value
    public static class View {
        private String id;
        private int version;
        private String subject;
        private String key;
        private String value;
    }

    /**
     * 从最新的有效事实开始逐条估算，放不下整条时跳过，继续尝试后面更短的事实。
     */
    public static List<View> project(MemorySnapshot memory, int limit, ToIntFunction<String> tokens) {
        List<View> result = new ArrayList<>();
        int remaining = limit;
        for (MemoryFact fact : activeFactsNewestFirst(memory)) {
            View view = new View(fact.getId(), fact.getVersion(), fact.getSubject(), fact.getKey(), fact.getValue());
            int cost = tokens.applyAsInt(Json.stringify(view));
            if (cost > remaining) continue;
            result.add(view);
            remaining -= cost;
        }
        return result;
    }

    private static List<MemoryFact> activeFactsNewestFirst(MemorySnapshot memory) {
        return memory.getFacts().stream().filter(MemoryFact::isActive)
                .sorted(Comparator.comparingInt(MemoryFact::getSource).reversed()).toList();
    }
}
