package trip.domain.trip;

import lombok.Value;

/**
 * 查询返回的景点候选，供模型选择日程，供程序核对景点名称和购票要求。
 */
@Value
public class Attraction {
    private String name;
    private String theme;

    /**
     * 标识是否需要门票，试算时据此区分免费景点和收费替代项。
     */
    private boolean ticketRequired;
}
