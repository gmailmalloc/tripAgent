package trip.application.port;

import java.time.Duration;

/**
 * 模型请求和检查点共享的模型名称、连接超时与输出选项。
 */
public interface ModelOptions {
    /**
     * 本次使用的模型标识，恢复执行时需要与检查点一致。
     */
    String getModel();
    String getIntentModel();
    String getMemoryModel();

    /**
     * 每类任务可单独收紧输出额度，留空时沿用该任务原有的窗口或动态估算值。
     */
    Integer getIntentInitialOutput();
    Integer getPlanningOutput();
    Integer getMemoryOutput();

    default int limit(Integer configured, int fallback) {
        if (configured == null) return fallback;
        if (configured < 1) throw new IllegalArgumentException("模型输出上限必须大于零。");
        return Math.min(configured, fallback);
    }

    Duration getConnectTimeout();
    Duration getReadTimeout();

    /**
     * 意图提取请求是否显式要求模型返回 JSON 对象。
     */
    boolean isIntentJson();

    /**
     * 历史偏好提取单独控制 JSON 输出模式。
     */
    boolean isSummaryJson();
}
