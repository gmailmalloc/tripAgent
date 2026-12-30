package trip.domain.trip;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Immutable;
import trip.domain.shared.Text;

import java.beans.ConstructorProperties;
import java.util.List;

/**
 * 每天只记录景点名称，按列表顺序游览。
 */
@Value
public class DayPlan {
    private static final int MAX_ATTRACTIONS = 6;

    /**
     * 相对出发日的序号，从 1 开始。跨天的连续性由 {@link Trip} 统一检查。
     */
    private int day;
    private List<String> attractions;

    /**
     * 每一天至少安排一个有效景点，校验数量和名称后复制列表，避免外部修改。
     */
    @ConstructorProperties({"day", "attractions"})
    public DayPlan(int day, List<String> attractions) {
        if (day < 1 || attractions == null || attractions.isEmpty() || attractions.size() > MAX_ATTRACTIONS
                || attractions.stream().anyMatch(Text::isBlank)) {
            throw new BizException("每天需要 1 至 " + MAX_ATTRACTIONS + " 个有效景点。");
        }
        this.day = day;
        this.attractions = Immutable.list(attractions);
    }
}
