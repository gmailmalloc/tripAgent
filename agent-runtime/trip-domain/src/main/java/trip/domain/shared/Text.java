package trip.domain.shared;

/**
 * 保留全角空格等 Unicode 空白的处理规则。
 */
public final class Text {
    private Text() {}

    public static boolean isBlank(String text) {
        return text == null || text.codePoints().allMatch(Character::isWhitespace);
    }

    /**
     * 按 Unicode 码点从两端移除空白，保留原文内部内容。
     */
    public static String strip(String text) {
        int start = 0, end = text.length();
        while (start < end && Character.isWhitespace(text.codePointAt(start))) {
            start += Character.charCount(text.codePointAt(start));
        }
        while (end > start && Character.isWhitespace(text.codePointBefore(end))) {
            end -= Character.charCount(text.codePointBefore(end));
        }
        return text.substring(start, end);
    }
}
