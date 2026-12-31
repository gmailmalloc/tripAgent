package trip.domain.conversation;

import trip.domain.memory.MemoryFact;
import trip.domain.memory.MemoryOperation;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 偏好修改要能在用户原话中找到对应的主体和内容。不同主体使用相同的偏好值也不能互相覆盖。
 */
final class PreferenceEvidence {
    private static final Pattern TEMPORARY = Pattern.compile(
            "(?:仅|只)(?:限|在|这|本)|(?:不要|不用|别|无需)(?:再)?(?:记|保存|存储)");
    private static final Pattern DECLARATION = Pattern.compile("(?:平时|现在|一直)?(?:喜欢|偏好|想吃|爱|习惯|吃|想要|改成|改为)");
    private static final Pattern REMOVE = Pattern.compile("(?:请)?(?:忘掉|忘记|删除|撤销|取消)");
    private static final Pattern PUNCTUATION = Pattern.compile("[。！!.,，;；]+$");

    private PreferenceEvidence() {}

    /**
     * 提取器有时用角色名描述第一人称。只在整句确实是本人的直接声明时归一主体，
     * 不更改其他人的操作，也不跳过后续证据、去重和版本核验。
     */
    static MemoryOperation resolveSpeaker(MemoryOperation op, String source) {
        if (op.getOp() != MemoryOperation.Action.ADD || !"用户".equals(op.getSubject())
                || !compact(source).matches(declaration("我", compact(op.getValue())))) return op;
        return new MemoryOperation(op.getOp(), "我", op.getKey(), op.getValue(), op.getTargetId(),
                op.getExpectedVersion(), op.getEvidence(), op.getSource());
    }

    static boolean temporary(String text) {
        return TEMPORARY.matcher(text).find();
    }

    /**
     * 按用户原句和既有事实判断目标。只有唯一有效事实时才允许省略被修改对象。
     */
    static boolean supports(MemoryOperation op, MemoryFact prior, List<MemoryFact> facts, String source) {
        if (temporary(source)) return false;
        String subject = prior == null ? op.getSubject() : prior.getSubject();
        String key = prior == null ? op.getKey() : prior.getKey();
        return matches(source, op.getEvidence(), subject, key, op.getValue(),
                op.getOp() == MemoryOperation.Action.DELETE, prior != null, facts);
    }

    static boolean supportsRecovered(MemoryFact fact, MemoryFact prior, List<MemoryFact> facts, String text) {
        if (temporary(text) || fact.getEvidence() == null) return false;
        return matches(text, fact.getEvidence(), fact.getSubject(), fact.getKey(), fact.getValue(),
                !fact.isActive(), prior != null, facts);
    }

    private static boolean matches(String source, String evidenceText, String subject, String key, String proposed,
                                   boolean remove, boolean known, List<MemoryFact> facts) {
        String raw = compact(source);
        String evidence = compact(evidenceText);
        if (evidence.isEmpty() || !raw.contains(evidence)) return false;
        boolean unique = facts.stream().filter(MemoryFact::isActive).count() == 1;
        if (remove)
            return matchesRemoval(raw, subject, key, unique, facts);

        String value = compact(proposed);
        if (value.isEmpty() || !evidence.contains(value)) return false;
        String statement = declaration(subject, value);
        for (String clause : raw.split("[，,。;；]")) {
            if (!clause.contains(evidence) && !evidence.contains(clause)) continue;
            if (clause.matches(statement)) return true;
        }
        return known && unique && raw.matches("(?:改成|改为)" + Pattern.quote(value));
    }

    /**
     * 只有整条消息都在描述既有主体的新口味时，才要求重新核对“找店”提案。
     * 临时要求和同时含有找店请求的复合表达不触发这个判断。
     */
    static boolean declaresTasteChange(String text, String flavor, List<MemoryFact> facts) {
        if (flavor == null || temporary(text)) return false;
        String raw = compact(text);
        for (MemoryFact fact : facts) {
            if (!fact.isActive() || !"口味".equals(fact.getKey()) || flavor.equals(fact.getValue())) continue;
            if (raw.matches(declaration(fact.getSubject(), flavor))) return true;
        }
        return false;
    }

    private static String declaration(String subject, String value) {
        return Pattern.quote(compact(subject)) + DECLARATION.pattern() + Pattern.quote(value) + "(?:口味)?";
    }

    private static boolean matchesRemoval(String raw, String subject, String key, boolean unique,
                                          List<MemoryFact> facts) {
        String action = REMOVE.pattern();
        if (unique && raw.matches(action)) return true;
        String target = action + Pattern.quote(compact(subject)) + "的?";
        if (raw.matches(target + Pattern.quote(compact(key)) + "(?:偏好)?")) return true;
        long count = facts.stream().filter(MemoryFact::isActive).filter(f -> subject.equals(f.getSubject())).count();
        return count == 1 && raw.matches(target + "偏好");
    }

    private static String compact(String text) {
        return PUNCTUATION.matcher(text.replaceAll("(?U)\\s+", "")).replaceFirst("");
    }
}
