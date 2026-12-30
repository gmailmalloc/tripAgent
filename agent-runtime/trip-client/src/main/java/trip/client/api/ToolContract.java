package trip.client.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import trip.domain.hotel.HotelTier;
import trip.domain.trip.DayPlan;

import java.util.List;

/**
 * 工具名与入参为模型、应用和 MCP 共用的协议。
 */
public final class ToolContract {
    private ToolContract() {}
    public static final String CHECK_TICKETS = "check_tickets";
    public static final String SEARCH_HOTELS = "search_hotels";
    public static final String SEARCH_ATTRACTIONS = "search_attractions";
    public static final String FIND_RESTAURANTS = "find_restaurants";

    /**
     * 模型可提交候选日程与住宿选择，实际房票总额由程序计算。
     */
    public static final String EVALUATE_ITINERARY = "evaluate_itinerary";

    /**
     * 工具入参的公共类型，绑定工具时指定各自可解码的具体请求。
     */
    public interface Input {}

    /**
     * 约定试算工具可以接收的字段与含义，供工具参数描述和请求解码共用。
     */
    public interface Evaluation extends Input {
        @JsonPropertyDescription("完整日程。每一天包含 day 和 attractions 景点名称数组。只调整酒店或同日替换已有门票时省略。")
        List<DayPlan> getSchedule();

        @JsonPropertyDescription("选择查到的酒店档次，多日行程必填")
        HotelTier getHotelTier();

        @JsonPropertyDescription("仅在已查到无票且用户允许替代时填写新的收费景点名称")
        String getAlternative();
    }

    /**
     * 描述模型提交的单日安排，日序号和景点名称列表都必须提供。
     */
    public interface Day {
        @JsonProperty(required = true)
        @JsonPropertyDescription("从 1 开始的连续日序")
        int getDay();

        @JsonProperty(required = true)
        @JsonPropertyDescription("从查询结果选择景点，仅使用名称")
        List<String> getAttractions();
    }
}
