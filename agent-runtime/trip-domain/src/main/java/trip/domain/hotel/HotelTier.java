package trip.domain.hotel;

/**
 * 模型和领域服务共用的住宿档次，具体价格由模拟计价规则提供。
 */
public enum HotelTier {
    COMFORT, ECONOMY;

    /**
     * 对外提供稳定的小写档次名，避免受运行环境语言设置影响。
     */
    public String getValue() { return name().toLowerCase(java.util.Locale.ROOT); }
}
