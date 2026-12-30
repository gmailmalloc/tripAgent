package trip.domain.dining;

import lombok.Value;

/**
 * 独立展示的当地特色饭店推荐，包含招牌菜和口味，不占用日程或房票预算。
 */
@Value
public class Restaurant {
    private String name;
    private String specialty;
    private String flavor;
}
