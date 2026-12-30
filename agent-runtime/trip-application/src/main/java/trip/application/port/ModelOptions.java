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
