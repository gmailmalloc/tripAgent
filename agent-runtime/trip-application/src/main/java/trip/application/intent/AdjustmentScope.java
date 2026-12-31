package trip.application.intent;

import trip.BizException;
import trip.domain.planning.TripChangePolicy;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static trip.application.intent.IntentProposal.Adjust.*;

/**
 * 从本轮原文和已核对的提案收窄备选范围。模型只能选择范围内的候选，触发条件由业务结果决定。
 * 不保存额外的授权字段，恢复时用原会话和检查点里的原文重建相同的限制。
 */
public final class AdjustmentScope {
    private AdjustmentScope() {}

    /**
     * 只识别明确指定的条件和单一目标，遇到未支持的表达时不扩大权限。
     * 提案可能只引用条件分句，因此同时读取紧随其后的选择分句。
     */
    private static final Pattern CONDITION = Pattern.compile("没票|无票|余票不足");
    private static final Pattern TICKET_TARGET = Pattern.compile(
            "(?:^|[,，。;；!！])(?:只有|如果|若)?(?:" + CONDITION.pattern() + ")(?:才|就|时|则)?[,，]?"
                    + "(?:换景点[,，])?(?:只允许|允许)?(?:选|改看|可去|换成|换)([^,，。;；!?！？]+)(?=$|[,，。;；!！])");
    private static final Pattern HOTEL_TARGET = Pattern.compile(
            "(?:只有|如果|若)?(?:超预算|超出预算|超支)(?:才|就|时|则)?(?:允许)?(?:换成?|改住|改为)([^,，。;；!?！？]+)");

    /**
     * 先核实原提案的证据，再把误填进直接修改的条件目标降为备选。
     * “先看甲，无票换乙”中的甲仍是首选。不能把乙直接写入工作副本。
     */
    static IntentProposal normalizeTicket(IntentProposal request, Trip base, String text) {
        TripChanges patch = request.getChanges();
        if (patch == null || patch.getTicketName() == null || patch.getTicketName().equals(base.getTicketName()))
            return request;
        String selected = patch.getTicketName();
        String target = ticketTarget(text);
        if (selected.equals(target)) {
            if (base.getTicketName() == null || request.getEvidence().stream()
                    .anyMatch(e -> e.getField() == TICKET.getPermission() && e.getEffect() != ChangeAuthorization.Effect.ALLOW))
                throw BizException.clarification("请先明确原票和无票时允许选择的景点。");
            return request.asTicketFallback();
        }
        if (CONDITION.matcher(text).find() && !CONDITION.split(text, 2)[0].contains(selected))
            throw BizException.clarification("未能核实换票条件和备选景点，请分别说明。");
        return request;
    }

    /**
     * 从完整原文取唯一的条件目标，不能让模型截掉条件或问号。
     */
    public static String ticketTarget(String text) {
        if (text == null) return null;
        Matcher match = TICKET_TARGET.matcher(text.replaceAll("(?U)\\s+", ""));
        if (!match.find()) return null;
        String target = match.group(1);
        return match.find() ? null : target;
    }

    public static TripChangePolicy from(ValidatedIntent intent, HotelTier previous, String text, TravelPolicy policy) {
        IntentProposal request = intent.getRequest();
        HotelTier first = request.getHotelTier() == null ? previous : request.getHotelTier();
        String target = request.getAlternatives().contains(TICKET) ? ticketTarget(text) : null;
        String hotel = alternativeHotel(request, text);
        return new TripChangePolicy(first, tierFor(hotel, policy), intent.getCandidate().getTicketName(), target);
    }

    /**
     * 条件和目标可以分别出现在相邻分句。只从用户引用的条件起点解析，不用候选名做子串匹配。
     */
    private static String alternativeHotel(IntentProposal request, String text) {
        if (!request.getAlternatives().contains(HOTEL_TIER)) return null;
        for (ChangeAuthorization.Evidence evidence : request.getEvidence()) {
            if (evidence.getField() != HOTEL_TIER.getPermission() || evidence.getEffect() != ChangeAuthorization.Effect.ALLOW)
                continue;
            int start = text.indexOf(evidence.getSource());
            if (start < 0) return null;
            String clause = text.substring(start).replaceAll("(?U)\\s+", "");
            Matcher match = HOTEL_TARGET.matcher(clause);
            return match.lookingAt() ? match.group(1) : null;
        }
        return null;
    }

    /**
     * 酒店名称来自当前供给目录，配置增加档次时无需在工具里维护名称映射。
     */
    static HotelTier tierFor(String name, TravelPolicy policy) {
        if (name == null) return null;
        for (TravelPolicy.Rate rate : policy.getHotels()) {
            if (name.equals(rate.getName()) || (name + "酒店").equals(rate.getName())
                    || name.equalsIgnoreCase(rate.getTier().getValue())) return rate.getTier();
        }
        return null;
    }
}
