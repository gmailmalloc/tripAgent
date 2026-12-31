package trip.domain.trip;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Text;

import java.time.LocalDate;
import java.util.Objects;

import static trip.domain.trip.Trip.MAX_DAYS;
import static trip.domain.trip.Trip.MAX_TRAVELERS;

/**
 * 出行条件可跨多轮逐项补齐。每次合并都重新核对人数、预算、日期与游览日之间的约束。
 */
@Value
public class TripRequirement {
    private String destination;

    /**
     * 行程首日的日期，结合游览日序号推算实际查票日期。
     */
    private LocalDate startDate;
    private Integer days;
    private Integer qty;

    /**
     * 全员整段行程的房票预算，单位为元。未提供时不做超支判断。
     */
    private Integer budget;
    private String ticketName;

    /**
     * 从第 1 天开始计数的游览日，不能超过行程天数。
     */
    private Integer ticketDay;

    TripRequirement(String destination, LocalDate startDate, Integer days, Integer qty,
                    Integer budget, String ticketName, Integer ticketDay) {
        validateNames(destination, ticketName);
        validateConditions(days, qty, budget);
        validateTicketDay(ticketName, ticketDay, days);
        validateDates(startDate, days);
        this.destination = destination;
        this.startDate = startDate;
        this.days = days;
        this.qty = qty;
        this.budget = budget;
        this.ticketName = ticketName;
        this.ticketDay = ticketDay;
    }

    /**
     * 切换城市时不沿用原门票。首次指定项目但没有游览日时，默认安排在首日。
     */
    TripRequirement merge(TripChanges edit) {
        String city = choose(edit.getDestination(), destination);
        boolean moved = destination != null && !destination.equals(city);
        String entry = choose(edit.getTicketName(), moved ? null : ticketName);
        Integer visit = choose(edit.getTicketDay(), moved ? null : ticketDay);
        if (entry != null && visit == null) visit = 1;
        return new TripRequirement(city, choose(edit.getStartDate(), startDate), choose(edit.getDays(), days),
                choose(edit.getQty(), qty), choose(edit.getBudget(), budget), entry, visit);
    }

    /**
     * 同日换票能保留其他景点。换城市、天数或游览日以及首次增加门票均需重新编排。
     */
    boolean requiresReplan(TripRequirement next) {
        return destination != null && !destination.equals(next.destination)
                || !Objects.equals(days, next.days) || !Objects.equals(ticketDay, next.ticketDay)
                || ticketName == null && next.ticketName != null;
    }

    private static <T> T choose(T proposed, T original) {
        return proposed == null ? original : proposed;
    }

    private static void validateNames(String destination, String ticketName) {
        if (destination != null && Text.isBlank(destination) || ticketName != null && Text.isBlank(ticketName))
            throw new BizException("目的地和门票名称不能为空。");
    }

    private static void validateConditions(Integer days, Integer qty, Integer budget) {
        if (days != null && (days < 1 || days > MAX_DAYS)) throw new BizException("行程应为 1 至 " + MAX_DAYS + " 天。");
        if (qty != null && (qty < 1 || qty > MAX_TRAVELERS)) throw new BizException("人数应为 1 至 " + MAX_TRAVELERS + " 人。");
        if (budget != null && budget < 0) throw new BizException("预算不能为负数。");
    }

    private static void validateTicketDay(String ticketName, Integer ticketDay, Integer days) {
        if (ticketName != null && ticketDay == null) throw new BizException("请指定查票日期。");
        if (ticketDay != null && (ticketDay < 1 || ticketDay > MAX_DAYS || days != null && ticketDay > days))
            throw new BizException("门票日期超出行程，请重新指定第几天。");
    }

    private static void validateDates(LocalDate startDate, Integer days) {
        if (startDate != null && (startDate.getYear() < 1 || startDate.getYear() > 9999 ||
                days != null && startDate.plusDays(days - 1).getYear() > 9999))
            throw new BizException("日期超出范围。");
    }
}
