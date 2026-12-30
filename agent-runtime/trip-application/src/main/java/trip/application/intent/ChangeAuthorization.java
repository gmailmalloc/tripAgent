package trip.application.intent;

import lombok.Value;
import trip.BizException;
import trip.domain.hotel.HotelTier;
import trip.domain.shared.Text;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import java.util.EnumMap;
import java.util.List;
import java.util.Objects;

import static trip.application.intent.ChangeAuthorization.Field.*;

/**
 * 语义抽取交给模型。Java 只检查实际差异、授权作用域、值及其原文来源。
 */
public final class ChangeAuthorization {
    /**
     * 分别标识具体字段、调整备选方案的权限以及申请报价的权限。
     */
    public enum Field {
        DESTINATION, START_DATE, DAYS, QTY, BUDGET, TICKET_NAME, TICKET_DAY, HOTEL_TIER, SCHEDULE,
        CHANGE_HOTEL, CHANGE_TICKET, CHANGE_SCHEDULE, QUOTE
    }

    /**
     * 区分同意修改、保留原值和明确拒绝，只有 ALLOW 可以支持实际变更。
     */
    public enum Effect { ALLOW, KEEP, DENY }

    /**
     * 模型为一项选择或授权提供的依据，包含授权方向、目标值和用户原文。
     */
    @Value
    public static class Evidence {
        private Field field;
        private Effect effect;

        /**
         * 字段变更时填写目标值，仅授予调整权限或申请报价时为空。
         */
        private String value;

        /**
         * 必须来自本轮输入的完整分句，保留否定和限定条件。
         */
        private String source;
    }

    /**
     * 每个授权项只接受一条证据，重复项交由上层纠正或澄清。
     */
    private final EnumMap<Field, Evidence> entries = new EnumMap<>(Field.class);

    private ChangeAuthorization(List<Evidence> evidence, String user) {
        for (Evidence item : evidence) {
            if (item.getField() == null || item.getEffect() == null || !isClause(user, item.getSource()))
                throw new BizException("请逐项引用本轮原文的完整分句，包含限定和否定条件。");
            if (entries.put(item.getField(), item) != null)
                throw new BizException("同一字段有多条授权，请先澄清。");
        }
    }

    /**
     * 先核对证据出处，再分别检查行程差异与附加动作，最后排除保留原选项和允许替换之间的冲突。
     */
    static void check(Trip before, Trip after, HotelTier previousTier, IntentProposal proposal, String user) {
        ChangeAuthorization auth = new ChangeAuthorization(proposal.getEvidence(), user);
        auth.checkTripChanges(before, after, proposal.getChanges());
        auth.checkActions(previousTier, proposal);
        auth.rejectConflict(HOTEL_TIER, CHANGE_HOTEL);
        auth.rejectConflict(TICKET_NAME, CHANGE_TICKET);
        auth.rejectConflict(SCHEDULE, CHANGE_SCHEDULE);
    }

    /**
     * 比较聚合更新前后的实际值，对确有变化的字段核实授权。
     */
    private void checkTripChanges(Trip before, Trip after, TripChanges patch) {
        if (patch == null) return;
        change(DESTINATION, before.getDestination(), after.getDestination());
        change(START_DATE, before.getStartDate(), after.getStartDate());
        change(DAYS, before.getDays(), after.getDays());
        change(QTY, before.getQty(), after.getQty());
        change(BUDGET, before.getBudget(), after.getBudget());
        /*
         * 切换城市时清空的旧门票、未指定时默认的首日均由聚合根派生。
         */
        if (patch.getTicketName() != null) change(TICKET_NAME, before.getTicketName(), after.getTicketName());
        if (patch.getTicketDay() != null) change(TICKET_DAY, before.getTicketDay(), after.getTicketDay());
    }

    /**
     * 单独检查住宿档次、替换权限和申请报价。允许规划行程不会自动获得这些权限。
     */
    private void checkActions(HotelTier previousTier, IntentProposal proposal) {
        if (proposal.getHotelTier() != null && proposal.getHotelTier() != previousTier)
            require(HOTEL_TIER, proposal.getHotelTier().getValue());
        /*
         * 首次编排 SCHEDULE 不授予重排既有日程的权限。
         */
        for (IntentProposal.Adjust adjustment : proposal.getAlternatives()) require(adjustment.getPermission(), null);
        if (proposal.getType() == IntentProposal.Type.PREVIEW_QUOTE) require(QUOTE, null);
    }

    /**
     * 若要求保持原选项或拒绝变更，同时又允许对应的替换动作，阻止继续执行。
     */
    private void rejectConflict(Field selection, Field alternative) {
        Evidence choice = entries.get(selection);
        Evidence adjustment = entries.get(alternative);
        if (choice != null && choice.getEffect() != Effect.ALLOW
                && adjustment != null && adjustment.getEffect() == Effect.ALLOW)
            throw new BizException("保持原选项与备选授权冲突，请先澄清。");
    }

    private <T> void change(Field field, T previous, T proposed) {
        if (!Objects.equals(previous, proposed)) require(field, String.valueOf(proposed));
    }

    /**
     * 核对正向授权和目标值。目的地与门票名称还必须出现在所引用的原文中。
     */
    private void require(Field field, String value) {
        Evidence entry = entries.get(field);
        if (entry == null || entry.getEffect() != Effect.ALLOW || !Objects.equals(value, entry.getValue()))
            throw new BizException("变更缺少一致的正向原文依据：" + field);
        if ((field == DESTINATION || field == TICKET_NAME) && !entry.getSource().contains(value))
            throw new BizException("地点或门票名称必须直接来自本轮原文。");
    }

    /**
     * 只允许完整分句，不能从一句话中间截出恰好相反的指令。
     */
    private static boolean isClause(String user, String source) {
        if (Text.isBlank(source)) return false;
        int start = user.indexOf(source);
        if (start < 0) return false;
        return startsClause(user, start) && endsClause(user, start + source.length());
    }

    private static boolean startsClause(String text, int start) {
        while (start > 0 && Character.isWhitespace(text.charAt(start - 1))) start--;
        return start == 0 || boundary(text.codePointBefore(start));
    }

    private static boolean endsClause(String text, int end) {
        while (end < text.length() && Character.isWhitespace(text.charAt(end))) end++;
        return end == text.length() || boundary(text.codePointAt(end));
    }

    private static boolean boundary(int codePoint) {
        /*
         * 引号、括号、连字符不构成可独立截取的分句。
         */
        return Character.getType(codePoint) == Character.OTHER_PUNCTUATION;
    }
}
