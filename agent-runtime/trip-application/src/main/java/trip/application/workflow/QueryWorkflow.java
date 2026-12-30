package trip.application.workflow;

import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.application.intent.IntentProposal;
import trip.domain.booking.BookingOrder;
import trip.domain.planning.TripEvaluation;
import trip.domain.trip.Trip;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 根据本轮工作副本生成可核实的答复，供固定查询和自主规划交付共用。
 */
@Component
public class QueryWorkflow {
    public String itinerary(AgentContext c) {
        Trip t = c.getTrip();
        if (t.getSchedule().isEmpty()) return "还没有每日安排。";
        return t.getDestination() + " " + t.getDays() + " 天 " + t.getQty() + " 人\n"
                + t.getSchedule().stream().map(d -> "第 " + d.getDay() + " 天 · " + String.join(" → ", d.getAttractions()))
                        .collect(Collectors.joining("\n"));
    }

    /**
     * 用已完成的房票试算展示合计和预算差额，超支时明确提示不可预订。
     */
    public String price(AgentContext c) {
        TripEvaluation p = c.getPlan();
        if (p == null) return "还没有完成房票试算。";
        Integer budget = c.getTrip().getBudget();
        String amount = (p.getHotel()==null ? "住宿" : p.getHotel()) + " " + p.getHotelCny()
                + " 元，门票 " + p.getTicketCny() + " 元，房票合计 " + p.getTotalCny() + " 元。";
        if (budget==null) return amount;
        return amount + "预算 " + budget + " 元，" + (p.isFeasible() ? "剩余 " + (budget-p.getTotalCny())
                + " 元。" : "超支 " + p.getExcessCny() + " 元，不能预订。");
    }

    /**
     * 区分尚未查票、已模拟预订和只查到可售库存，避免把查询结果误当成锁票。
     */
    public String ticket(AgentContext c) {
        if (c.getTicket()==null) return "尚未核实门票。";
        if (BookingOrder.locked(c.getOrder())) return "门票已模拟预订。";
        return c.getTicket().getProduct() + " " + c.getTicket().getQty() + " 张，"
                + (c.getTicket().isAvailable() ? "可售，未锁票。" : "余票不足。");
    }

    /**
     * 展示已查询的当地特色饭店，推荐内容不计入房票预算。
     */
    public String restaurants(AgentContext c) {
        if (c.getRestaurants().isEmpty()) return "暂无推荐，可让我推荐当地特色饭店。";
        return c.getTrip().getDestination() + "特色饭店（模拟推荐，不计入预算）\n" +
                c.getRestaurants().stream().map(r -> r.getName()+" · "+r.getSpecialty()+"（"+r.getFlavor()+"）")
                        .collect(Collectors.joining("\n"));
    }

    /**
     * 按用户查询的顺序生成答复，相同结果只保留一次。
     */
    public List<String> answer(AgentContext context, IntentProposal intent) {
        Set<String> answers = new LinkedHashSet<>();
        for (IntentProposal.Field field : intent.getQueries()) {
            appendAnswer(answers, context, field);
        }
        return new ArrayList<>(answers);
    }

    private void appendAnswer(Set<String> answers, AgentContext context, IntentProposal.Field field) {
        switch (field) {
            case ITINERARY: answers.add(itinerary(context)); break;
            case TICKET: answers.add(ticket(context)); break;
            case HOTEL: case TOTAL: case REMAINING: answers.add(price(context)); break;
            case RESTAURANTS: answers.add(restaurants(context)); break;
            case PREFERENCES: answers.add(preferences(context)); break;
            case ORDER: answers.add(orderStatus(context)); break;
        }
    }

    private String preferences(AgentContext context) {
        return context.preferences().isEmpty() ? "还没有记录偏好。" : context.preferences();
    }

    private String orderStatus(AgentContext context) {
        return BookingOrder.locked(context.getOrder()) ? "已模拟预订，未真实扣款。" : "尚未下单。";
    }
}
