package trip.application.agent;

import lombok.Value;
import trip.application.config.AgentSettings;

import java.beans.ConstructorProperties;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 单条用户消息的执行上限。各模型阶段共享，恢复检查点时继续使用已消耗的额度。
 */
@Value
public class RunLimits {
    /**
     * 累计执行时间上限，含模型排队、退避和工具等待。
     */
    private Duration timeout;

    /**
     * 输入和输出合计的 Token 上限。
     */
    private int tokens;

    /**
     * 包括瞬时错误重试在内的模型请求次数上限。
     */
    private int modelRequests;

    /**
     * 工具名到单项上限的映射。未配置的工具只受全局次数限制。
     */
    private Map<String,Integer> toolLimits;

    @ConstructorProperties({"timeout", "tokens", "modelRequests", "toolLimits"})
    public RunLimits(Duration timeout, int tokens, int modelRequests, Map<String,Integer> toolLimits) {
        validateLimits(timeout, tokens, modelRequests);
        this.timeout = timeout;
        this.tokens = tokens;
        this.modelRequests = modelRequests;
        this.toolLimits = checkedToolLimits(toolLimits);
    }

    private static void validateLimits(Duration timeout, int tokens, int modelRequests) {
        if (timeout == null || timeout.toMillis() < 1 || tokens < 1 || modelRequests < 1)
            throw new IllegalArgumentException("执行时限、Token 和模型请求上限必须大于零");
    }

    /**
     * 复制并校验单项上限，未配置的工具仍受整轮总次数限制。
     */
    private static Map<String,Integer> checkedToolLimits(Map<String,Integer> toolLimits) {
        Map<String,Integer> copy = toolLimits == null ? Map.of() : Map.copyOf(toolLimits);
        if (copy.values().stream().anyMatch(n -> n < 1))
            throw new IllegalArgumentException("单工具额度必须为正数");
        return copy;
    }

    private static class Defaults {
        static final RunLimits VALUE = loadDefaults();
    }

    public static RunLimits defaults() { return Defaults.VALUE; }

    private static RunLimits loadDefaults() {
        Properties values = AgentSettings.executionDefaults();
        Map<String,Integer> limits = toolAllowances(values);
        return new RunLimits(Duration.parse(values.getProperty("trip.execution.timeout")),
                Integer.parseInt(values.getProperty("trip.execution.tokens")),
                Integer.parseInt(values.getProperty("trip.execution.model-requests")), limits);
    }

    /**
     * 从默认配置中按工具名提取次数上限，供纯 Java 入口创建执行额度。
     */
    private static Map<String,Integer> toolAllowances(Properties values) {
        Map<String,Integer> limits = new HashMap<>();
        String prefix = "trip.execution.tool-limits[";
        for (String key : values.stringPropertyNames()) {
            if (key.startsWith(prefix) && key.endsWith("]"))
                limits.put(key.substring(prefix.length(), key.length() - 1), Integer.parseInt(values.getProperty(key)));
        }
        return limits;
    }
}
