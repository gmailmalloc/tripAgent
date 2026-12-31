package trip;

/**
 * 可以直接向用户或工具调用方展示的业务错误。
 */
public final class BizException extends RuntimeException {
    /**
     * 执行层按错误类别决定是否纠正模型输出、重试瞬时故障或停止本轮。
     */
    public enum Kind { OTHER, OUTPUT_LIMIT, INPUT_LIMIT, TURN_LIMIT, CONFIGURATION, RATE_LIMIT, TRANSIENT, PROTOCOL, CLARIFICATION }

    /**
     * 尚未开始流式响应时可返回给 HTTP 调用方的状态码。
     */
    private final int status;

    /**
     * 应用层判断如何处理失败的依据，避免通过匹配提示文字推断错误类型。
     */
    private final Kind kind;
    public Kind getKind() { return kind; }

    /**
     * 用户授权不明确时必须由用户补充，不能让同一模型重试并自行扩大许可。
     */
    public static BizException clarification(String message) {
        return new BizException(400, message, Kind.CLARIFICATION);
    }

    public BizException(String message) {
        this(400, message);
    }

    public BizException(int status, String message) {
        this(status,message,Kind.OTHER);
    }

    public BizException(int status, String message, Kind kind) {
        super(message);
        this.kind = kind;
        this.status = status;
    }

    public int getStatus() {
        return status;
    }
}
