package trip.domain.planning;

import lombok.Value;
import trip.domain.hotel.HotelOffer;
import trip.domain.hotel.HotelTier;
import trip.domain.shared.Immutable;
import trip.domain.shared.Text;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.domain.trip.Trip;

import java.beans.ConstructorProperties;
import java.util.*;

/**
 * 同一份不可变计价依据供酒店、MCP、试算和确认使用。
 */
@Value
public class TravelPolicy {
    /**
     * 住宿档次及全员每晚固定价格，首项作为默认档次。
     */
    private List<Rate> hotels;

    /**
     * 单人门票价格，查票回执、试算与报价复核使用同一单价。
     */
    private int ticketUnitCny;

    /**
     * 模拟库存未配置指定产品或景点时采用的默认票数。
     */
    private int capacity;

    /**
     * 模拟库存覆盖值，完整产品名称的优先级高于景点名称。
     */
    private Map<String,Integer> stock;

    /**
     * 从生成报价开始计算的有效秒数。
     */
    private int quoteSeconds;

    /**
     * 允许在推荐请求和用户偏好中匹配的口味选项。
     */
    private List<String> diningOptions;

    /**
     * 一个住宿档次对应的套餐，每晚价格已覆盖全部出行人。
     */
    @Value
    public static class Rate {
        private HotelTier tier;
        private String name;
        private int nightlyCny;
    }

    @ConstructorProperties({"hotels","ticketUnitCny","capacity","stock","quoteSeconds","diningOptions"})
    public TravelPolicy(List<Rate> hotels, int ticketUnitCny, int capacity, Map<String,Integer> stock, int quoteSeconds,
                        List<String> diningOptions) {
        validateSupply(hotels, ticketUnitCny, capacity, stock, quoteSeconds);
        validateHotels(hotels, ticketUnitCny);
        validateDiningOptions(diningOptions);

        this.hotels = Immutable.list(hotels);
        this.ticketUnitCny = ticketUnitCny;
        this.capacity = capacity;
        this.stock = Immutable.map(stock);
        this.quoteSeconds = quoteSeconds;
        this.diningOptions = Immutable.list(diningOptions);
    }

    private static void validateSupply(List<Rate> hotels, int ticketUnitCny, int capacity,
                                       Map<String,Integer> stock, int quoteSeconds) {
        if (ticketUnitCny <= 0 || capacity < 0 || quoteSeconds <= 0 || hotels == null || stock == null
                || stock.values().stream().anyMatch(n -> n == null || n < 0))
            throw new IllegalArgumentException("票价、库存或报价有效期无效");
    }

    /**
     * 校验各档次完整且唯一，并按最大天数和人数检查总额是否可能溢出。
     */
    private static void validateHotels(List<Rate> hotels, int ticketUnitCny) {
        Set<HotelTier> found = EnumSet.noneOf(HotelTier.class);
        for (Rate rate : hotels) {
            validateRate(rate, found);
            long maxTotal = (long) rate.nightlyCny * (Trip.MAX_DAYS - 1) + (long) ticketUnitCny * Trip.MAX_TRAVELERS;
            if (maxTotal > Integer.MAX_VALUE) throw new IllegalArgumentException("房票价格超出可计价范围");
        }
        if (found.size() != HotelTier.values().length) throw new IllegalArgumentException("缺少住宿档次");
    }

    private static void validateRate(Rate rate, Set<HotelTier> found) {
        if (rate == null || rate.tier == null || !found.add(rate.tier) || Text.isBlank(rate.name) || rate.nightlyCny <= 0)
            throw new IllegalArgumentException("住宿档次重复或价格无效");
    }

    private static void validateDiningOptions(List<String> diningOptions) {
        if (diningOptions == null || diningOptions.stream().anyMatch(Text::isBlank)
                || new HashSet<>(diningOptions).size() != diningOptions.size())
            throw new IllegalArgumentException("餐饮偏好缺失、重复或为空");
    }

    public HotelTier defaultTier() { return hotels.get(0).tier; }

    /**
     * 按当前城市和档次生成套餐，全员住宿总额只需用每晚单价乘住宿晚数。
     */
    public HotelOffer offer(Trip trip, HotelTier tier) {
        Rate rate = hotels.stream().filter(r -> r.tier == tier).findFirst().orElseThrow(IllegalArgumentException::new);
        return new HotelOffer(trip.getDestination() + Trip.PRODUCT_SEPARATOR + rate.name, tier,
                rate.nightlyCny, Math.multiplyExact(trip.getNights(), rate.nightlyCny));
    }

    /**
     * 根据模拟库存判断是否能满足本次购票人数，返回查询结果，不扣减库存。
     */
    public TicketAvailability check(TicketQuery query) {
        String product = query.getProduct();
        int remaining = availableStock(product);
        return new TicketAvailability(product, query.getDate(), query.getSession(), query.getQty(),
                remaining >= query.getQty(), ticketUnitCny, false);
    }

    /**
     * 依次按含城市的产品名、景点名、默认容量查找可售数量。
     */
    private int availableStock(String product) {
        int start = product.lastIndexOf(Trip.PRODUCT_SEPARATOR);
        String item = start < 0 ? product : product.substring(start + Trip.PRODUCT_SEPARATOR.length());
        return stock.getOrDefault(product, stock.getOrDefault(item, capacity));
    }
}
