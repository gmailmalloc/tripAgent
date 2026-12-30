package trip.bootstrap;

import jakarta.annotation.Resource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import trip.adapter.web.TripController;
import trip.application.config.AgentSettings;
import trip.application.service.TripSessionService;
import trip.client.json.WebJsonConfiguration;
import trip.infrastructure.checkpoint.SQLiteRunRegistry;
import trip.infrastructure.llm.ModelConfig;
import trip.infrastructure.persistence.SessionStore;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 仅在 Servlet 环境中组装 HTTP 接口、会话服务和 SQLite 存储。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ComponentScan(basePackageClasses = {TripController.class, SessionStore.class, SQLiteRunRegistry.class})
@Import({WebJsonConfiguration.class, TripSessionService.class})
public class WebConfiguration {
    /**
     * 提供会话数据库的基础路径。
     */
    @Resource
    private TripProperties properties;

    /**
     * 对外展示当前模型名称，连接参数留在服务端。
     */
    @Resource
    private ModelConfig modelConfig;

    /**
     * 控制同时处理对话计算的工作线程数。
     */
    @Resource
    private AgentSettings settings;

    @Bean String modelName() { return modelConfig.getModel(); }

    @Bean Path sessionDatabase() { return properties.getDatabase(); }

    /**
     * 在会话库旁单独保存运行记录和检查点，允许未提交的回合独立恢复或清理。
     */
    @Bean Path checkpointDatabase() {
        Path db=properties.getDatabase();
        return db.resolveSibling(db.getFileName()+".checkpoints.db");
    }

    /**
     * 调度整轮对话计算。HTTP 线程负责推送和提交，单次模型调用另由模型线程池执行。
     */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService modelWorkers() { return Executors.newFixedThreadPool(settings.getWebWorkers()); }
}
