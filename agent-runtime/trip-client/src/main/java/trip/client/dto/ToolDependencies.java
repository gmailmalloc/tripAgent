package trip.client.dto;

import lombok.Value;
import java.time.LocalDate;

/**
 * 每种只读工具拥有自己的缓存依赖。
 */
public interface ToolDependencies {
    /**
     * 按门票产品、游览日期和人数识别同一查询，当前行程统一使用全天场次。
     */
    @Value
    class Tickets implements ToolDependencies {
        private String product;
        private LocalDate date;
        private Integer qty;
    }

    /**
     * 住宿为全员套餐，城市和晚数相同即可复用本轮查询结果。
     */
    @Value
    class Hotels implements ToolDependencies {
        private String destination;
        private int nights;
    }

    /**
     * 模拟景点列表仅随城市变化。
     */
    @Value
    class Attractions implements ToolDependencies {
        private String city;
    }

    /**
     * 口味变化会影响候选饭店，同城的不同偏好不能共用结果。
     */
    @Value
    class Restaurants implements ToolDependencies {
        private String city;
        private String preference;
    }
}
