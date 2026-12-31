package trip.domain.dining;

import lombok.Value;
import trip.domain.shared.Immutable;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次推荐的口味条件。偏好允许保留其他候选，指定和排除是必须满足的条件。
 * 只影响饭店展示，不改变行程及预订金额。
 */
@Value
public class DiningPreference {
    public enum Effect { PREFER, REQUIRE, EXCLUDE }

    private String flavor;
    private Effect effect;

    /**
     * 排除项不能作为正向筛选条件发给供应商。
     */
    public String searchFlavor() {
        return effect == Effect.EXCLUDE ? null : flavor;
    }

    /**
     * 供应商可能返回城市默认列表。先校验条件，再把偏好项稳定排到前面。
     */
    public List<Restaurant> select(List<Restaurant> candidates) {
        if (flavor == null) return Immutable.list(candidates);
        List<Restaurant> selected = new ArrayList<>();
        List<Restaurant> others = new ArrayList<>();
        for (Restaurant option : candidates) {
            if (flavor.equals(option.getFlavor())) {
                if (effect != Effect.EXCLUDE) selected.add(option);
            } else if (effect != Effect.REQUIRE) {
                others.add(option);
            }
        }
        selected.addAll(others);
        return Immutable.list(selected);
    }
}
