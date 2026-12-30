package trip.application.agent;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.intent.IntentProposal;
import trip.application.workflow.QueryWorkflow;
import trip.client.api.ToolContract;
import trip.domain.hotel.HotelOffer;
import trip.domain.planning.TripEvaluation;

/**
 * 规划模型可以申请结束，实际答复仅使用已验证的业务结果。
 */
@Component
public class ResultValidator {
    /**
     * 复用查询工作流的展示规则，保证规划答复和后续查询采用相同的业务数据。
     */
    @Resource
    private QueryWorkflow queries;

    /**
     * 返回第一个尚未满足的要求。纯饭店推荐无需试算行程，其余任务还要检查余票和住宿。
     */
    public String feedback(AgentContext context) {
        IntentProposal goal = context.getExecution().getIntent().getRequest();
        if (requiresRestaurants(context) && context.getRestaurants().isEmpty()) return "还没有查到当地特色饭店。";
        if (goal.getType() == IntentProposal.Type.RECOMMEND_FOOD) return null;

        String ticketIssue = ticketFeedback(context, goal);
        if (ticketIssue != null) return ticketIssue;
        if (context.getSearch().getTrials().isEmpty()) return "请查询必要信息并提交每日景点完成试算。";
        return hotelFeedback(context, goal);
    }

    private boolean requiresRestaurants(AgentContext context) {
        return context.getExecution().getAllowedTools().contains(ToolContract.FIND_RESTAURANTS);
    }

    /**
     * 区分尚未查票和已查无票，只有用户允许替换时才提示模型改选景点。
     */
    private String ticketFeedback(AgentContext context, IntentProposal goal) {
        if (context.getTrip().getTicketName() != null && context.getTicket() == null) return "请查当前门票余量。";
        if (context.getTicket() == null || context.getTicket().isAvailable()) return null;
        return goal.getAlternatives().contains(IntentProposal.Adjust.TICKET)
                ? "当前无票，请选择已查到的替代景点，重新试算并查票。" : "余票不足，未获授权更换景点。";
    }

    /**
     * 仅在超预算且获准调整住宿时，从已查询的候选中寻找价格更低且尚未试算的档次。
     */
    private String hotelFeedback(AgentContext context, IntentProposal goal) {
        if (context.getPlan().isFeasible() || !goal.getAlternatives().contains(IntentProposal.Adjust.HOTEL_TIER))
            return null;
        for (HotelOffer option : context.getSearch().getHotels()) {
            if (!context.getSearch().tried(option.getHotelTier()) && option.getHotelCny() < context.getPlan().getHotelCny())
                return "当前方案超预算，可按授权换" + option.getHotel() + "重新试算。";
        }
        return null;
    }

    /**
     * 按本轮允许的业务范围组合已验证的结果，并明确列出未完成的要求。
     */
    String check(AgentContext context, String missing) {
        StringBuilder answer = new StringBuilder();
        if (context.getExecution().getAllowedTools().contains(ToolContract.EVALUATE_ITINERARY))
            appendItinerary(answer, context);
        if (requiresRestaurants(context) && !context.getRestaurants().isEmpty())
            answer.append("\n").append(queries.restaurants(context));
        if (missing != null) answer.append("\n未完成要求：").append(missing);
        return answer.toString().strip();
    }

    /**
     * 列出未被采纳的超预算试算，再展示当前方案、费用和已有的查票结果。
     */
    private void appendItinerary(StringBuilder answer, AgentContext context) {
        for (TripEvaluation trial : context.getSearch().getTrials()) {
            if (!trial.isFeasible() && !trial.equals(context.getPlan()))
                answer.append(trial.getHotel()).append("试算 ").append(trial.getTotalCny())
                        .append(" 元，超预算 ").append(trial.getExcessCny()).append(" 元。\n");
        }
        if (!context.getSearch().getTrials().isEmpty())
            answer.append(queries.itinerary(context)).append("\n").append(queries.price(context));
        if (context.getTicket() != null) answer.append("\n").append(queries.ticket(context));
    }

    /**
     * 拒绝空答复，避免把没有实际回复的问答写入会话。
     */
    public static String requireReply(String content) {
        if (content == null || content.isBlank()) throw new BizException(502, "模型未返回有效答复，本轮未保存。");
        return content.strip();
    }
}
