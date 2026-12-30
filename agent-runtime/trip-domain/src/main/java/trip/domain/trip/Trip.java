package trip.domain.trip;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Immutable;
import trip.domain.shared.Text;

import java.beans.ConstructorProperties;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 行程聚合根。日期按天，房票按全员总额计价。
 */
@Value
public class Trip {
    public static final String PRODUCT_SEPARATOR = " · ";
    public static final String ALL_DAY = "全天";
    public static final int MAX_DAYS = 31;
    public static final int MAX_TRAVELERS = 1000;

    /**
     * 首次实际修改时分配的行程标识，后续多轮调整沿用同一标识。
     */
    private String tripId;

    /**
     * 旅行条件或日程发生变化时递增。试算与报价用它判断是否仍适用于当前行程。
     */
    private int version;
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

    /**
     * 按天连续排列的景点安排。收集条件期间允许为空，提交日程时要求覆盖全部天数。
     */
    private List<DayPlan> schedule;

    /**
     * 新建和修改均经过同一组条件校验，已编排的日程还要与天数和门票日期一致。
     */
    @ConstructorProperties({"tripId","version","destination","startDate","days","qty","budget","ticketName","ticketDay","schedule"})
    private Trip(String tripId, int version, String destination, LocalDate startDate, Integer days,
                 Integer qty, Integer budget, String ticketName, Integer ticketDay, List<DayPlan> schedule) {
        validateNames(destination, ticketName);
        validateConditions(days, qty, budget);
        validateTicketDay(ticketName, ticketDay, days);
        validateDates(startDate, days);

        this.tripId = tripId;
        this.version = version;
        this.destination = destination;
        this.startDate = startDate;
        this.days = days;
        this.qty = qty;
        this.budget = budget;
        this.ticketName = ticketName;
        this.ticketDay = ticketDay;
        this.schedule = schedule == null ? Collections.emptyList() : Immutable.list(schedule);
        if (!this.schedule.isEmpty()) validateSchedule(this.schedule);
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

    /**
     * 新会话从无标识、版本为零的空行程开始，允许逐轮补齐条件。
     */
    public static Trip empty() {
        return new Trip(null, 0, null, null, null, null, null, null, null, null);
    }

    private static <T> T choose(T proposed, T original) {
        return proposed == null ? original : proposed;
    }

    /**
     * 把本轮明确给出的条件合并到原行程，判断原日程能否继续使用。
     * 切换城市时不沿用旧门票。若合并后内容未变，直接返回原行程并保留版本。
     */
    public Trip update(TripChanges edit) {
        if (edit == null) return this;
        String city = choose(edit.getDestination(), destination);
        boolean moved = destination != null && !destination.equals(city);
        Integer length = choose(edit.getDays(), days);
        String entry = choose(edit.getTicketName(), moved ? null : ticketName);
        Integer visit = resolveTicketDay(edit, moved, entry);
        boolean reset = mustReplan(moved, length, entry, visit);

        Trip next = new Trip(tripId, version, city, choose(edit.getStartDate(), startDate), length,
                choose(edit.getQty(), qty), choose(edit.getBudget(), budget), entry, visit,
                reset ? null : replaceTicket(entry));
        return equals(next) ? this : next.revised(next.schedule);
    }

    /**
     * 优先采用本次指定的游览日序号。同城时可沿用原序号，有门票但未指定游览日时默认第 1 天。
     */
    private Integer resolveTicketDay(TripChanges edit, boolean moved, String entry) {
        Integer visit = choose(edit.getTicketDay(), moved ? null : ticketDay);
        if (entry != null && visit == null) return 1;
        return visit;
    }

    /**
     * 换城市、改变天数或游览日、首次加入门票时清空旧日程，等待重新编排。
     */
    private boolean mustReplan(boolean moved, Integer length, String entry, Integer visit) {
        return moved || !Objects.equals(length, days) || !Objects.equals(visit, ticketDay)
                || ticketName == null && entry != null;
    }

    /**
     * 同日换票保留其他景点和顺序，避免一次换票隐式清空日程及已有住宿选择。
     */
    private List<DayPlan> replaceTicket(String next) {
        if (schedule.isEmpty() || Objects.equals(ticketName, next)) return schedule;
        List<DayPlan> updated = new ArrayList<>(schedule);
        int index = ticketDay - 1;
        List<String> stops = new ArrayList<>(schedule.get(index).getAttractions());
        Collections.replaceAll(stops, ticketName, next);
        updated.set(index, new DayPlan(ticketDay, stops));
        return updated;
    }

    /**
     * 生成下一版行程，保持已有标识并推进业务版本，让基于旧条件的试算可以被识别。
     */
    private Trip revised(List<DayPlan> daysPlan) {
        String id = tripId == null ? UUID.randomUUID().toString().replace("-", "") : tripId;
        return new Trip(id, Math.incrementExact(version), destination, startDate, days, qty, budget,
                ticketName, ticketDay, daysPlan);
    }

    /**
     * 校验整份候选日程，只有安排发生变化时才生成新版本。
     */
    public Trip withSchedule(List<DayPlan> candidate) {
        validateSchedule(candidate);
        return schedule.equals(candidate) ? this : revised(candidate);
    }

    /**
     * 核对提交天数，再逐日检查日期顺序和门票项目的位置。
     */
    private void validateSchedule(List<DayPlan> candidate) {
        if (days == null || candidate == null || candidate.size() != days)
            throw new BizException("请一次提交完整的每日景点。");
        for (int i = 0; i < days; i++) validateDay(candidate.get(i), i + 1);
    }

    /**
     * 要求日序号从 1 开始连续递增，指定的门票项目只能出现在约定的那一天。
     */
    private void validateDay(DayPlan day, int expectedDay) {
        if (day == null || day.getDay() != expectedDay) throw new BizException("行程必须从第 1 天连续排列。");
        if (ticketName != null && day.getAttractions().contains(ticketName) != ticketDay.equals(expectedDay))
            throw new BizException("请仅在第 " + ticketDay + " 天安排" + ticketName + "。");
    }

    public String getProduct() { return ticketName == null ? null : destination + PRODUCT_SEPARATOR + ticketName; }

    /**
     * 将用户指定的第几天换算为实际游览日期，缺少任一日期条件时暂不查票。
     */
    public LocalDate getDate() { return ticketDay == null || startDate == null ? null : startDate.plusDays(ticketDay - 1); }
    public String getSession() { return ALL_DAY; }
    public int getNights() { return days == null ? 0 : days - 1; }
}
