package trip.application.config;

import lombok.Getter;
import trip.client.config.RuntimeFiles;

import java.io.IOException;
import java.io.StringReader;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * 每个应用上下文读取一次。外置 agent.properties 可只覆盖需要修改的键。
 */
@Getter
public final class AgentSettings {
    /**
     * 控制规划循环的结束条件、意图纠正和模型重试。
     */
    private final AgentLoopProperties loop;

    /**
     * 解析相对日期时，按此时区为模型提供当天日期。
     */
    private final ZoneId zone;

    /**
     * 筛选近期上下文时最多读取的历史消息条数。
     */
    private final int historyMessages;

    /**
     * 意图识别和规划请求中最多附带的近期消息条数。
     */
    private final int recentMessages;

    /**
     * 意图识别时每条历史消息最多保留的字符数。
     */
    private final int excerptChars;
    private final int intentOutput;

    /**
     * 估算完整请求时，为聊天模板额外预留的 Token 数。
     */
    private final int messageOverhead;

    /**
     * 单批摘要允许的最大用户消息条数。
     */
    private final int summaryBatch;
    private final int summaryAge;
    private final int summaryTokens;

    /**
     * 摘要重试时允许附带的已有偏好上限，单位为 Token。
     */
    private final int retryContext;

    /**
     * 摘要失败后，依据历史处理位置推进的消息条数安排重试。
     */
    private final int summaryDelay;
    private final int summaryAttempts;
    private final int summaryBase;
    private final int summaryExtra;
    private final int summaryCap;

    /**
     * 处理模型请求的工作线程数，与工具执行线程池分开配置。
     */
    private final int modelWorkers;
    private final int toolWorkers;

    /**
     * 限制等待执行的工具任务数，避免请求无限积压。
     */
    private final int toolQueue;
    private final int idleSeconds;
    private final int webWorkers;
    private final int mcpTimeout;
    private final int mcpExit;
    private final int busyMs;

    /**
     * 执行检查点的保留时间，单位为秒。
     */
    private final int checkpointTtl;

    /**
     * 清理过期检查点的间隔，单位为秒。
     */
    private final int checkpointSweep;
    private final int requestBytes;

    /**
     * 流式响应的心跳间隔，单位为秒。
     */
    private final int heartbeat;
    private final String offlineModel;

    /**
     * 按模型名称片段匹配需要显式关闭思考模式的模型。
     */
    private final List<String> thinkingDisabled;

    private AgentSettings(Properties values) {
        loop = loopProperties(values);

        zone = ZoneId.of(values.getProperty("context.zone"));
        historyMessages = positive(values, "context.history-messages");
        recentMessages = positive(values, "context.recent-messages");
        excerptChars = positive(values, "context.excerpt-chars");
        intentOutput = positive(values, "context.intent-output");
        messageOverhead = positive(values, "context.message-overhead");

        summaryBatch = positive(values, "summary.batch-size");
        summaryAge = positive(values, "summary.max-age-messages");
        summaryTokens = positive(values, "summary.batch-tokens");
        retryContext = positive(values, "summary.retry-context");
        summaryDelay = positive(values, "summary.retry-delay-messages");
        summaryAttempts = positive(values, "summary.attempts");
        summaryBase = positive(values, "summary.base-output");
        summaryExtra = positive(values, "summary.extra-output");
        summaryCap = positive(values, "summary.max-source-output");

        modelWorkers = positive(values, "workers.model");
        toolWorkers = positive(values, "workers.tools");
        toolQueue = positive(values, "workers.queue");
        idleSeconds = positive(values, "workers.idle-seconds");
        webWorkers = positive(values, "workers.web");

        mcpTimeout = positive(values, "mcp.timeout-seconds");
        mcpExit = positive(values, "mcp.exit-seconds");
        busyMs = positive(values, "db.busy-ms");
        checkpointTtl = positive(values, "checkpoint.ttl-seconds");
        checkpointSweep = positive(values, "checkpoint.sweep-seconds");
        requestBytes = positive(values, "web.max-request-bytes");
        heartbeat = positive(values, "web.heartbeat-seconds");

        offlineModel = values.getProperty("model.offline-name");
        thinkingDisabled = disabledThinkingModels(values);
        validateSettings();
    }

    private static AgentLoopProperties loopProperties(Properties values) {
        return new AgentLoopProperties(
                positive(values, "loop.turns"),
                positive(values, "loop.tool-calls"),
                positive(values, "loop.stagnant-batches"),
                positive(values, "loop.intent-attempts"),
                positive(values, "loop.graph-steps"),
                Integer.parseInt(values.getProperty("loop.model-retries")),
                positive(values, "loop.retry-delay-ms"),
                positive(values, "loop.retry-reserve-ms"));
    }

    private static List<String> disabledThinkingModels(Properties values) {
        return Arrays.stream(values.getProperty("model.disable-thinking-for")
                        .toLowerCase(Locale.ROOT).split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    /**
     * 校验跨字段约束，确保至少有一次规划机会及一轮交付空间。
     */
    private void validateSettings() {
        if (loop.getMaxTurns() < 2 || loop.getModelRetries() < 0 || recentMessages > historyMessages
                || requestBytes == Integer.MAX_VALUE || offlineModel.isBlank())
            throw new IllegalArgumentException("请检查轮次、重试、历史窗口、请求大小或离线模型配置。");
    }

    public boolean disableThinking(String model) {
        String name = model.toLowerCase(Locale.ROOT);
        return thinkingDisabled.stream().anyMatch(name::contains);
    }

    private static int positive(Properties values, String key) {
        int value = Integer.parseInt(values.getProperty(key));
        if (value < 1) throw new IllegalArgumentException(key + " 必须为正数");
        return value;
    }

    /**
     * 供纯 Java 入口读取和 Spring 相同的执行额度。
     */
    public static Properties executionDefaults() {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(RuntimeFiles.defaults("trip-defaults.properties")));
            return properties;
        } catch (IOException ex) {
            throw new IllegalStateException("执行额度配置不可读", ex);
        }
    }

    /**
     * 先加载内置默认值，再合并外部配置。未知配置项直接报错，避免拼写错误悄悄生效。
     */
    public static AgentSettings load() {
        try {
            Properties settings = new Properties();
            settings.load(new StringReader(RuntimeFiles.defaults("agent.properties")));
            Properties overrides = new Properties();
            overrides.load(new StringReader(RuntimeFiles.read("agent.properties")));
            applyOverrides(settings, overrides);
            return new AgentSettings(settings);
        } catch (IOException ex) {
            throw new IllegalStateException("代理配置不可读", ex);
        }
    }

    private static void applyOverrides(Properties settings, Properties overrides) {
        for (String key : overrides.stringPropertyNames()) {
            if (!settings.containsKey(key)) throw new IllegalArgumentException("未知设置 " + key);
            settings.setProperty(key, overrides.getProperty(key));
        }
    }
}
