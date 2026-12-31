package trip.application.intent;

import trip.BizException;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.Trip;

import java.text.Normalizer;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static trip.application.intent.ChangeAuthorization.Field.*;

/**
 * 只核对能从用户原文直接确定的写入条件。模型不能给自己的提案签发授权。
 * 对无法独立确定的金额、方向或报价请求，要求用户给出单一的明确指令。
 */
final class WriteEvidence {
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");
    private static final Pattern BUDGET_EXPRESSION = Pattern.compile(
            "(?:请)?(?:把|将)?(?:房票|总)?预算(?:改成|调整为|改为|为|是|设为|=|:)?([0-9]+)元?");
    /**
     * 否定或问句只能触发澄清，不能仅凭出现某个数字、地点或动作就推导出写权限。
     */
    private static final Pattern UNCERTAIN = Pattern.compile("不[要能改换许想]|[别勿][改换]|禁止|[?？]");
    /**
     * 人数、天数只接受明确数量。条件句、询问和房型说明不能单独授予数量变更权限。
     */
    private static final Pattern UNCONFIRMED_COUNT = Pattern.compile(
            "如果|假如|是否|[吗呢]$|[人位]间|[.到至~][0-9]");
    private static final Pattern COUNT = Pattern.compile(
            "(第)?([0-9零〇一二两三四五六七八九十百千]+)(人|位|名|天)");
    private static final Pattern TENS = Pattern.compile("([一二三四五六七八九]?)十([一二三四五六七八九]?)");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern CONDITION = Pattern.compile("如果|只有|若|超预算|超出预算|超支");
    private static final Pattern HOTEL = Pattern.compile(
            "(?:请|现在)?(?:先试|首选|改住|换成?|改为|住|选择)(.+?)[。.!]?");
    private static final Pattern QUOTE_EXPRESSION = Pattern.compile(
            "(?:确认预算后,?)?(?:请)?(?:按当前方案)?(?:再)?(?:申请|生成|出具)(?:一次|一份)?(?:模拟)?报价[。.!]?");
    private static final Pattern SEPARATOR = Pattern.compile("[,。;!\\r\\n]");

    private WriteEvidence() {}

    /**
     * 规范化全角字符和空格后逐分句取值。只接受单一的预算声明，拒绝把人数等数值挪作预算。
     */
    static void requireBudget(String user, String source, int proposed) {
        Integer amount = readBudget(source);
        if (amount == null || amount != proposed || !amount.equals(readBudget(user)))
            throw BizException.clarification("未能核对预算。请用“预算改为…元”单独说明全员总额。");
    }

    private static Integer readBudget(String text) {
        Integer amount = null;
        for (String clause : SEPARATOR.split(normalize(text))) {
            if (!clause.contains("预算") || !clause.chars().anyMatch(Character::isDigit)) continue;
            Matcher matcher = BUDGET_EXPRESSION.matcher(clause);
            if (!matcher.matches() || amount != null) return null;
            try {
                amount = Integer.valueOf(matcher.group(1));
            } catch (NumberFormatException outOfRange) {
                return null;
            }
        }
        return amount;
    }

    /**
     * 有明确数字和单位时，按字段独立核实，不能把日期、人数和天数互相挪用。
     * 不含阿拉伯数字的口语仍由意图提取处理。
     */
    static void checkLiteral(ChangeAuthorization.Field field, String source, String value) {
        String clause = normalize(source);
        if (UNCERTAIN.matcher(clause).find())
            throw BizException.clarification("变更依据包含否定或疑问，请直接说明需要修改的条件。");
        if (value != null && field == START_DATE) {
            Matcher date = DATE.matcher(clause);
            if (date.find() && (!date.group().equals(value) || date.find()))
                throw BizException.clarification("请明确唯一的出发日期。");
        }
    }

    /**
     * 同时核对证据分句和完整原文。提案可以保留供澄清，但不能用提案自身证明人数。
     * 第几天是游览日，不能拿来证明旅程天数。
     */
    static boolean confirmedCounts(Trip before, Trip after, String text) {
        return unchangedOrConfirmed(QTY, before.getQty(), after.getQty(), text)
                && unchangedOrConfirmed(DAYS, before.getDays(), after.getDays(), text)
                && (before.getTicketName() == null && Integer.valueOf(1).equals(after.getTicketDay())
                || unchangedOrConfirmed(TICKET_DAY, before.getTicketDay(), after.getTicketDay(), text));
    }

    private static boolean unchangedOrConfirmed(ChangeAuthorization.Field field, Integer oldValue,
                                              Integer next, String text) {
        return next == null || Objects.equals(oldValue, next) || confirmsCount(field, next, text);
    }

    static boolean confirmsCount(ChangeAuthorization.Field field, int proposed, String text) {
        String input = normalize(text);
        boolean found = false;
        for (String clause : SEPARATOR.split(input)) {
            Matcher count = COUNT.matcher(clause);
            while (count.find()) {
                ChangeAuthorization.Field actual = "天".equals(count.group(3))
                        ? (count.group(1) == null ? DAYS : TICKET_DAY) : QTY;
                if (actual != field) continue;
                if (field == QTY && count.group(1) != null) return false;
                if (count.start() > 0 && clause.charAt(count.start() - 1) == '-') return false;
                if (found || UNCERTAIN.matcher(clause).find() || UNCONFIRMED_COUNT.matcher(clause).find()
                        || countValue(count.group(2)) != proposed) return false;
                found = true;
            }
        }
        return found;
    }

    /**
     * 支持全半角数字和常用中文个位、十位数。复杂数量表达留给用户确认。
     */
    private static int countValue(String raw) {
        String digits = "零一二三四五六七八九";
        String value = raw.replace('两', '二');
        if (value.matches("[0-9]{1,4}")) return Integer.parseInt(value);
        if (value.length() == 1 && digits.contains(value)) return digits.indexOf(value);
        Matcher tens = TENS.matcher(value);
        if (!tens.matches()) return -1;
        int high = tens.group(1).isEmpty() ? 1 : digits.indexOf(tens.group(1));
        return high * 10 + digits.indexOf(tens.group(2));
    }

    /**
     * 首选档次需要直接选择的原文。仅在特定条件下允许的备选，不能当作本轮指定修改。
     */
    static void requireHotel(String user, String source, HotelTier tier, TravelPolicy policy) {
        if (UNCERTAIN.matcher(normalize(source)).find()
                || directHotel(source, policy) != tier || directHotel(user, policy) != tier)
            throw BizException.clarification("无法核实首选住宿，请明确要直接选择的酒店档次。");
    }

    /**
     * 按句保留条件作用范围，再按分句找出唯一的直接选择。既接受完整引用，也防止单独截取条件后半句。
     */
    private static HotelTier directHotel(String text, TravelPolicy policy) {
        HotelTier choice = null;
        for (String sentence : normalize(text).split("[。;!\\r\\n]")) {
            boolean conditional = false;
            for (String clause : sentence.split(",")) {
                conditional |= CONDITION.matcher(clause).find();
                Matcher selected = HOTEL.matcher(clause);
                if (!selected.matches()) continue;
                HotelTier tier = AdjustmentScope.tierFor(selected.group(1), policy);
                if (tier == null) continue;
                if (conditional || choice != null || UNCERTAIN.matcher(clause).find()) return null;
                choice = tier;
            }
        }
        return choice;
    }

    /**
     * 报价会锁定行程。必须由整条用户消息表达申请，截取的局部肯定分句不能单独生效。
     */
    static void requireQuote(String user) {
        if (!QUOTE_EXPRESSION.matcher(normalize(user)).matches())
            throw BizException.clarification("尚未确认申请报价。需要时请单独发送“申请模拟报价”。");
    }

    private static String normalize(String text) {
        return SPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("")
                .replaceAll("(?<=[0-9]),(?=[0-9]{3}(?:[^0-9]|$))", "");
    }
}
