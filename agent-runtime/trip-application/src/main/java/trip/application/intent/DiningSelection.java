package trip.application.intent;

import trip.BizException;
import trip.domain.dining.DiningPreference;
import trip.domain.memory.MemorySnapshot;

import java.util.Collection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static trip.domain.dining.DiningPreference.Effect.*;

/**
 * 把本轮表述翻译成推荐条件。目录提供可识别的口味，用户原文决定方向，
 * 模型提名只能用于核对，不能把排除项变成正向偏好。
 */
public final class DiningSelection {
    private static final Pattern CLAUSE = Pattern.compile("[,，。;；!！?？\\n]");
    private static final Pattern EXCLUDE_WORD = Pattern.compile("(?:不|别|避免|排除|除了)");
    private static final Pattern REQUIRE_WORD = Pattern.compile("(?:只|必须|限定)");

    private DiningSelection() {}

    public static DiningPreference resolve(String text, Collection<String> options,
                                           MemorySnapshot memory, String proposed) {
        DiningPreference direct = explicitChoice(text, options);
        if (direct == null) direct = new DiningPreference(memory.rememberedTaste(text, options), PREFER);
        if (direct.getFlavor() != null && proposed != null && !proposed.equals(direct.getFlavor()))
            throw BizException.clarification("推荐口味与本轮条件或已记录的偏好不符。请明确要按谁的什么口味推荐。");
        return direct;
    }

    /**
     * 只在口味所在分句判断方向。遇到多种条件或双重否定时先澄清。
     */
    private static DiningPreference explicitChoice(String text, Collection<String> options) {
        DiningPreference found = null;
        for (String clause : CLAUSE.split(text)) {
            for (String option : options) {
                int at = clause.indexOf(option);
                if (at < 0) continue;
                String prefix = clause.substring(0, at);
                String suffix = clause.substring(at + option.length());
                Matcher negative = EXCLUDE_WORD.matcher(prefix);
                boolean exclude = negative.find();
                boolean require = REQUIRE_WORD.matcher(prefix).find();
                if (found != null || exclude && (negative.find() || require)
                        || EXCLUDE_WORD.matcher(suffix).find())
                    throw BizException.clarification("请明确这次想优先、只选还是排除哪种口味。");
                found = new DiningPreference(option, exclude ? EXCLUDE : require ? REQUIRE : PREFER);
            }
        }
        return found;
    }
}
