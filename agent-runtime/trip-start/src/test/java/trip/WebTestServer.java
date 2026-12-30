package trip;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import trip.application.executor.TripChatExecutor;
import trip.bootstrap.TripProperties;
import trip.bootstrap.WebConfiguration;
import trip.infrastructure.llm.ModelConfig;

import java.nio.file.Path;

/**
 * 保留原有真实 HTTP、并发、断连测试，仅替换内嵌服务器启动方式。
 */
final class WebTestServer implements AutoCloseable {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableConfigurationProperties(TripProperties.class)
    @Import(WebConfiguration.class)
    static class TestWeb {}

    private final Path db;
    private final TripChatExecutor chatExecutor;
    private ServletWebServerApplicationContext context;

    WebTestServer(Path db, TripChatExecutor chatExecutor) {
        this.db = db;
        this.chatExecutor = chatExecutor;
    }

    void start() {
        SpringApplication app = new SpringApplication(TestWeb.class);
        app.addInitializers(ctx -> {
            ConfigurableListableBeanFactory beans = ctx.getBeanFactory();
            beans.registerSingleton("chatService", chatExecutor);
            beans.registerSingleton("policy", OfflineBeans.policy());
            beans.registerSingleton("agentSettings", OfflineBeans.settings());
            beans.registerSingleton("modelConfig",ModelConfig.of("http://localhost:9099", "离线模型", "mock"));
        });
        context = (ServletWebServerApplicationContext) app.run("--spring.profiles.active=test",
                "--trip.database=" + db, "--server.port=0", "--logging.level.root=WARN");
    }

    int port() { return context.getWebServer().getPort(); }
    @Override public void close() { context.close(); }
}
