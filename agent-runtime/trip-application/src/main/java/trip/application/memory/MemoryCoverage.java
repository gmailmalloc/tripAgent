package trip.application.memory;

import lombok.Value;
import trip.domain.memory.MemoryFact;

import java.util.BitSet;
import java.util.List;

/**
 * 只根据已保存的证据跨度判断覆盖率，不用词表猜测消息的意图。
 */
@Value
public class MemoryCoverage {
    /**
     * 区分已完整提取、可单独处理剩余片段、仍需提供整条原文三种情况。
     */
    public enum Status { FULLY_EXTRACTED, PARTIALLY_EXTRACTED, UNPROCESSED }
    private Status status;

    /**
     * 下一次摘要仍需读取的原文，完整覆盖时为空串。
     */
    private String remaining;

    /**
     * 按原文位置判断能否安全省略已提取的内容。证据与未覆盖文字交错时保留整条消息。
     */
    public static MemoryCoverage inspect(int source, String text, List<MemoryFact> facts) {
        BitSet covered = evidenceSpans(source, text, facts);
        if (covered.isEmpty()) return new MemoryCoverage(Status.UNPROCESSED, text);
        int first = -1, last = 0;
        for (int i = 0; i < text.length(); i++) {
            if (covered.get(i) || !Character.isLetterOrDigit(text.charAt(i))) continue;
            if (first < 0) first = i;
            last = i + 1;
        }
        if (first < 0) return new MemoryCoverage(Status.FULLY_EXTRACTED, "");
        /*
         * 证据只覆盖分句的一部分时保留整句，避免截掉否定或限定条件。
         */
        if (first <= covered.length()) return new MemoryCoverage(Status.UNPROCESSED, text);
        return new MemoryCoverage(Status.PARTIALLY_EXTRACTED, text.substring(first, last));
    }

    /**
     * 只标记来源编号相同且能在原文中定位的证据，重叠区间合并计算。
     */
    private static BitSet evidenceSpans(int source, String text, List<MemoryFact> facts) {
        BitSet covered = new BitSet(text.length());
        for (MemoryFact fact : facts) {
            if (source != fact.getSource() || fact.getEvidence() == null || fact.getEvidence().isBlank()) continue;
            int start = text.indexOf(fact.getEvidence());
            if (start >= 0) covered.set(start, start + fact.getEvidence().length());
        }
        return covered;
    }
}
