import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static java.time.temporal.ChronoUnit.MINUTES;

/**
 *  JDK 17 运行：java HangzhouTripDemo.java
 *  用固定的结构化需求代替大模型解析，用模拟数据代替地图、菜单和库存接口。
 *  已选活动与出行方式固定，仅求解住宿和第二天午餐，不调用任何下单接口。
 **/
public class HangzhouTripDemo {
    record Request(int hotelBudget, LocalTime arriveBy, String preferredDish) {}
    record Rejection(String id, String reason, long lateMinutes) {}
    record LunchQuery(String from, String to, LocalTime leaveAt, LocalTime arriveBy,
                      String dish, List<Rejection> rejected) {
        long travelAndQueueMinutes() {
            return MINUTES.between(leaveAt, arriveBy) - MEAL_MINUTES;
        }
    }
    record Walk(int day1, int day2, int day3) {
        int total() { return day1 + day2 + day3; }
    }
    record Hotel(String id, int nightlyPrice) {
        int totalPrice() { return nightlyPrice * 2; }
    }
    record Restaurant(String id, String dish, double rating, int optimisticTravel, int toRestaurant,
                      int queueMinutes, int toExhibit, int walkMeters) {}
    record LunchCheck(Restaurant restaurant, LocalTime atShop, LocalTime seated,
                      LocalTime finish, LocalTime arrival, long slack, String reason) {
        boolean feasible() { return reason.equals("OK"); }
    }
    record Plan(Hotel hotel, LunchCheck lunch, Walk walk) {}

    static final int MEAL_MINUTES = 60;
    static final LocalTime OPEN = LocalTime.of(11, 0), CLOSE = LocalTime.of(14, 0);
    /**
     *  三天固定活动的步行米数，不包含酒店进出路段和第二天午餐前后的两段路。
     **/
    static final Walk FIXED = new Walk(1000, 600, 800);
    static final List<Hotel> HOTELS = List.of(
        new Hotel("H1", 520), new Hotel("H2", 580), new Hotel("H3", 640)
    );
    static final Map<String, Walk> CONNECTIONS = Map.of(
        "H1", new Walk(1200, 1600, 800), "H2", new Walk(500, 600, 200),
        "H3", new Walk(400, 500, 200)
    );
    /**
     *  optimisticTravel 是两段路程的乐观下界，独立于分时段交通和排队估算。
     **/
    static final List<Restaurant> RESTAURANTS = List.of(
        new Restaurant("R1", "龙井虾仁", 4.8, 35, 20, 30, 25, 700),
        new Restaurant("R2", "龙井虾仁", 4.5, 20, 10, 10, 15, 400),
        new Restaurant("R3", "龙井虾仁", 4.3, 10, 5, 0, 10, 300),
        new Restaurant("R4", "龙井虾仁", 4.4, 25, 15, 5, 15, 800)
    );

    /**
     *  推荐器：三家均有符合要求的双床房，按两晚含税总价过滤。
     **/
    static List<Hotel> recommendHotels(int budget) {
        var hotels = new ArrayList<Hotel>();
        for (Hotel h : HOTELS) {
            boolean eligible = h.totalPrice() <= budget;
            System.out.printf("  %s 两晚 %d 元，%s%n", h.id, h.totalPrice(), eligible ? "入选" : "超预算");
            if (eligible) hotels.add(h);
        }
        return hotels;
    }

    /**
     *  推荐器：首次同菜按评分取前两家，补查排除已见项，并用路程下界粗筛。
     **/
    static List<Restaurant> recommendLunch(LunchQuery q) {
        var excluded = q.rejected.stream().map(Rejection::id).toList();
        boolean repairLateArrival = q.rejected.stream().anyMatch(x -> x.reason.equals("LATE_ARRIVAL"));
        System.out.printf("  %s %s → %s %s，%s，路程和排队合计最多 %d 分钟，排除 %s%n",
            q.from, q.leaveAt, q.to, q.arriveBy, q.dish, q.travelAndQueueMinutes(), excluded);
        var matches = new ArrayList<Restaurant>();
        for (Restaurant r : RESTAURANTS) {
            if (!r.dish.equals(q.dish) || excluded.contains(r.id)) continue;
            if (repairLateArrival && r.optimisticTravel > q.travelAndQueueMinutes()) {
                System.out.printf("  剔除 %s，路程至少 %d 分钟，超过 %d 分钟%n",
                    r.id, r.optimisticTravel, q.travelAndQueueMinutes());
                continue;
            }
            matches.add(r);
        }
        var candidates = matches.stream()
            .sorted(Comparator.comparingDouble(Restaurant::rating).reversed())
            .limit(2).toList();
        System.out.println("  推荐器返回 " + candidates.stream().map(Restaurant::id).toList());
        return candidates;
    }

    /**
     *  规划器：精算两段交通和候餐，早到需等开门，离店不得晚于打烊。
     **/
    static LunchCheck checkLunch(LunchQuery q, Restaurant r) {
        LocalTime atShop = q.leaveAt.plusMinutes(r.toRestaurant);
        LocalTime seated = (atShop.isBefore(OPEN) ? OPEN : atShop).plusMinutes(r.queueMinutes);
        LocalTime finish = seated.plusMinutes(MEAL_MINUTES);
        LocalTime arrival = finish.plusMinutes(r.toExhibit);
        long slack = MINUTES.between(arrival, q.arriveBy);
        String reason = finish.isAfter(CLOSE) ? "CLOSED" : slack < 0 ? "LATE_ARRIVAL" : "OK";
        System.out.printf("  %s 到店 %s，落座 %s，离店 %s，到馆 %s，余量 %+d 分钟，%s%n",
            r.id, atShop, seated, finish, arrival, slack, reason);
        return new LunchCheck(r, atShop, seated, finish, arrival, slack, reason);
    }

    static List<LunchCheck> planLunch(Request request) {
        var rejected = new ArrayList<Rejection>();
        /**
         *  最多两轮。首轮有解即停，优先减少查询，不承诺全库最优。
         **/
        for (int round = 1; round <= 2; round++) {
            System.out.println("午餐第 " + round + " 轮");
            var q = new LunchQuery("运河展馆", "特展馆", LocalTime.of(11, 40),
                request.arriveBy, request.preferredDish, List.copyOf(rejected));
            var candidates = recommendLunch(q);
            if (candidates.isEmpty()) break;
            var checked = candidates.stream().map(r -> checkLunch(q, r)).toList();
            var feasible = checked.stream().filter(LunchCheck::feasible).toList();
            if (!feasible.isEmpty()) return feasible;
            for (LunchCheck c : checked) {
                rejected.add(new Rejection(c.restaurant.id, c.reason, Math.max(0, -c.slack)));
            }
            System.out.println("  规划器返回冲突 " + rejected);
        }
        return List.of();
    }

    static List<Plan> plan(Request request) {
        System.out.printf("%n输入　两晚限额 %d 元，最晚 %s 到馆，少走路优先%n",
            request.hotelBudget, request.arriveBy);
        var hotels = recommendHotels(request.hotelBudget);
        if (hotels.isEmpty()) return List.of();
        var lunches = planLunch(request);
        var plans = new ArrayList<Plan>();
        for (Hotel h : hotels) {
            Walk connections = CONNECTIONS.get(h.id);
            for (LunchCheck lunch : lunches) {
                Restaurant r = lunch.restaurant;
                var walk = new Walk(FIXED.day1 + connections.day1,
                    FIXED.day2 + connections.day2 + r.walkMeters,
                    FIXED.day3 + connections.day3);
                plans.add(new Plan(h, lunch, walk));
                System.out.printf("  %s + %s 步行 %d + %d + %d = %d 米，住宿 %d 元%n",
                    h.id, r.id, walk.day1, walk.day2, walk.day3, walk.total(), h.totalPrice());
            }
        }
        plans.sort(Comparator.comparingInt((Plan p) -> p.walk.total())
            .thenComparingInt(p -> p.hotel.totalPrice()));
        return plans;
    }

    static void show(int budget, String deadline) {
        var plans = plan(new Request(budget, LocalTime.parse(deadline), "龙井虾仁"));
        if (plans.isEmpty()) {
            System.out.println("输出　当前候选中无解，保留原约束，请用户选择调整项。");
            return;
        }
        Plan best = plans.get(0);
        System.out.printf("输出　首选 %s + %s，住宿 %d 元，共步行 %d 米，预计 %s 到馆，待确认。%n",
            best.hotel.id, best.lunch.restaurant.id, best.hotel.totalPrice(), best.walk.total(), best.lunch.arrival);
    }

    public static void main(String[] args) {
        System.out.println("模拟杭州行程　2027-04-16 至 18，两位成人，一间双床房。");
        System.out.println("D1 湖滨短线，D2 运河展馆与特展，D3 茶文化体验。");
        System.out.println("D2 14:00 特展票两张可售未订，每人 80 元，先票后房，票价不占住宿预算。");
        show(1200, "13:45");
        show(1100, "13:45");
        show(1200, "13:00");
        show(1200, "12:50");
    }
}
