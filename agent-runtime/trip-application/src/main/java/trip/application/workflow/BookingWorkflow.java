package trip.application.workflow;

import org.springframework.stereotype.Component;
import trip.application.agent.AgentContext;
import trip.domain.booking.BookingDecision;
import trip.domain.booking.BookingQuote;

/**
 * 处理模拟预订的展示和审批。报价预览与用户确认分开执行。
 */
@Component
public class BookingWorkflow {
    /**
     * 将用户明确作出的决定交给预订聚合，确认成功后从订单读取实际模拟金额。
     */
    public String decide(AgentContext c, BookingDecision decision) {
        c.decide(decision);
        return decision.isApproved() ? "模拟预订成功，房票合计 " + c.getOrder().getTotalCny() + " 元。没有真实扣款。"
                : "已取消本次模拟报价。";
    }

    /**
     * 展示报价明细和确认方式，提醒用户在报价有效期内操作。
     */
    public String formatQuote(BookingQuote quote) {
        return "模拟报价：住宿 " + quote.getHotelCny() + " 元，门票 " + quote.getTicketCny() + " 元，合计 "
                + quote.getTotalCny() + " 元。请在有效期内通过报价面板确认或取消，未确认不会下单。";
    }
}
