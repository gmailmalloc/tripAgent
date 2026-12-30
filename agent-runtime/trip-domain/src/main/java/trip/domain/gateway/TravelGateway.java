package trip.domain.gateway;

import trip.domain.dining.Restaurant;
import trip.domain.hotel.HotelOffer;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Attraction;
import trip.domain.trip.Trip;
import java.util.List;

/**
 * 旅行供给查询接口。应用层通过它读取业务候选和余票，模拟数据与 MCP 通信由基础设施处理。
 */
public interface TravelGateway {
    /**
     * 查询指定产品在目标日期和场次能否满足出行人数，查询本身不锁票。
     */
    TicketAvailability tickets(TicketQuery query);

    /**
     * 按行程的城市和住宿晚数查询可选套餐。
     */
    List<HotelOffer> hotels(Trip trip);
    List<Attraction> attractions(String city);

    /**
     * 按目的地和有效口味偏好返回特色饭店，供用户单独查看。
     */
    List<Restaurant> restaurants(String city, String preference);
}
