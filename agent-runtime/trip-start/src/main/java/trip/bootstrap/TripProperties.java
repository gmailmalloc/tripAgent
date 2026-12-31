package trip.bootstrap;

import lombok.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.RunLimits;
import trip.application.port.ModelOptions;

import java.beans.ConstructorProperties;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/**
 * 将 trip 配置绑定为启动参数，区分模型连接、单次请求窗口和整轮执行额度。
 */
@ConfigurationProperties("trip")
@Value
public class TripProperties {
    /**
     * 会话和业务聚合的数据库路径，检查点数据库路径由它派生。
     */
    private Path database;
    private Llm llm;

    /**
     * 单次模型请求的上下文容量及各类消息的预留空间。
     */
    private ContextBudgetManager budget;

    /**
     * 每轮执行的资源上限，未显式配置时读取默认值。
     */
    private RunLimits execution;

    @ConstructorProperties({"database", "llm", "budget", "execution"})
    public TripProperties(Path database, Llm llm, ContextBudgetManager budget, RunLimits execution) {
        if (execution == null) execution = RunLimits.defaults();
        Objects.requireNonNull(database, "缺少 trip.database，请选择 online 或 test 环境");
        Objects.requireNonNull(llm, "缺少 trip.llm");
        Objects.requireNonNull(budget, "缺少 trip.budget");
        this.database = database;
        this.llm = llm;
        this.budget = budget;
        this.execution = execution;
    }

    /**
     * 模型连接与响应格式配置。意图提取和历史摘要可以分别选择是否启用 JSON 模式。
     */
    @Value
    public static class Llm implements ModelOptions {
        private String baseUrl;
        private String model;

        /**
         * 仅供模型客户端发起请求使用，模型连接配置的字符串表示中省略此值。
         */
        private String apiKey;
        private Duration connectTimeout;
        private Duration readTimeout;
        private boolean intentJson;
        private boolean summaryJson;

        /**
         * 规划使用主模型，提取和摘要可以指定同一网关的其他模型。未单独指定时保持单模型部署。
         */
        private String intentModel;
        private String memoryModel;
        private Integer intentInitialOutput;
        private Integer planningOutput;
        private Integer memoryOutput;

        @Override
        public String getIntentModel() {
            return resolveModel(intentModel);
        }

        @Override
        public String getMemoryModel() {
            return resolveModel(memoryModel);
        }

        private String resolveModel(String override) {
            return override == null || override.trim().isEmpty() ? getModel() : override.trim();
        }

        @Override public String getModel() { return model == null ? null : model.trim(); }

        /**
         * 诊断信息只展示模型名，避免随配置对象输出凭据。
         */
        @Override public String toString() { return "Llm[model=" + model + "]"; }
    }
}
