package trip.domain.shared;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 聚合与快照持有防御性副本，拒绝空元素以及空键值。
 */
public final class Immutable {
    private Immutable() {}

    /**
     * 按原顺序复制元素再封装只读列表，避免调用方增删元素改变已有快照。
     */
    public static <T> List<T> list(Collection<? extends T> values) {
        List<T> copy = new ArrayList<>(values.size());
        for (T value : values) copy.add(Objects.requireNonNull(value));
        return Collections.unmodifiableList(copy);
    }

    @SafeVarargs
    public static <T> List<T> listOf(T... values) {
        return list(Arrays.asList(values));
    }

    /**
     * 复制键值并保留迭代顺序，让查询结果和快照使用稳定的顺序。
     */
    public static <K,V> Map<K,V> map(Map<? extends K, ? extends V> values) {
        Map<K,V> copy = new LinkedHashMap<>();
        values.forEach((key, value) -> copy.put(Objects.requireNonNull(key), Objects.requireNonNull(value)));
        return Collections.unmodifiableMap(copy);
    }
}
