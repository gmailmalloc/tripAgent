package trip.bootstrap;

import jakarta.annotation.Resource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.RunLimits;
import trip.application.port.ModelOptions;
import trip.application.service.TripSessionService;
import trip.bootstrap.TripProperties.Llm;
import trip.domain.planning.TravelPolicy;
import trip.infrastructure.gatewayimpl.SimulationCatalog;
import trip.infrastructure.llm.ModelConfig;

/**
 * 装配 Agent 的应用服务、模型网关和模拟供应商。依赖持久化的会话服务由 WebConfiguration 单独引入。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TripProperties.class)
@ComponentScan(basePackages = {"trip.application", "trip.infrastructure.llm",
        "trip.infrastructure.gatewayimpl", "trip.infrastructure.mcp"}, excludeFilters =
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = TripSessionService.class))
public class AgentConfiguration {
    /**
     * 绑定本次启动使用的模型、上下文窗口和整轮执行上限。
     */
    @Resource
    private TripProperties properties;

    /**
     * 用当前激活的环境检查测试配置与在线配置是否冲突。
     */
    @Resource
    private Environment environment;

    /**
     * 模拟查询和本地试算共用的业务数据，保证两边采用相同的价格规则。
     */
    @Resource
    private SimulationCatalog catalog;

    /**
     * 先检查环境互斥条件，再将模型地址、名称和凭据交给模型配置对象。
     */
    @Bean ModelConfig modelConfig() {
        if (environment.acceptsProfiles(Profiles.of("test & online")))
            throw new IllegalStateException("test 和 online 不能同时启用。");
        Llm llm = properties.getLlm();
        return ModelConfig.of(llm.getBaseUrl(), llm.getModel(), llm.getApiKey());
    }

    @Bean ModelOptions modelOptions() { return properties.getLlm(); }

    /**
     * 提供单次模型请求可容纳的上下文大小。
     */
    @Bean ContextBudgetManager contextBudget() { return properties.getBudget(); }

    /**
     * 提供一条用户消息在多次规划、重试和工具执行中共享的额度上限。
     */
    @Bean RunLimits runLimits() { return properties.getExecution(); }

    @Bean static SimulationCatalog simulationCatalog() { return SimulationCatalog.load(); }

    @Bean TravelPolicy policy() { return catalog.getPolicy(); }
}
