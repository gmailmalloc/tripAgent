package trip.infrastructure.gatewayimpl;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.domain.dining.Restaurant;
import trip.domain.gateway.TravelGateway;
import trip.domain.hotel.HotelOffer;
import trip.domain.ticket.*;
import trip.domain.trip.*;

import java.util.List;
import java.util.function.Function;

/**
 * 将旅行查询分派到模拟数据源。门票通过本机 MCP 查询，酒店、景点和餐厅直接读取本地目录。
 */
@Component("travelGateway")
public class SimulatedTravelGateway implements TravelGateway {
    /**
     * 用于生成住宿套餐和筛选本地景点、餐厅的模拟目录。
     */
    @Resource
    private SimulationCatalog catalog;

    /**
     * 由 Spring 注入的票务查询入口，隔离调用方与 MCP 子进程通信细节。
     */
    @Resource(name = "ticketLookup")
    private Function<TicketQuery, TicketAvailability> check;

    @Override public TicketAvailability tickets(TicketQuery q) { return check.apply(q); }

    /**
     * 无住宿需求时返回空列表，否则按各档次计算整段住宿套餐。
     */
    @Override public List<HotelOffer> hotels(Trip trip) {
        if (trip.getNights()==0) return List.of();
        return catalog.getPolicy().getHotels().stream().map(rate -> catalog.getPolicy().offer(trip, rate.getTier())).toList();
    }

    @Override public List<Attraction> attractions(String city) { return catalog.attractions(city); }

    @Override public List<Restaurant> restaurants(String city, String preference) {
        return catalog.restaurants(city, preference);
    }
}
