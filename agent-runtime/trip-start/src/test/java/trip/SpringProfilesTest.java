package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import trip.adapter.web.LocalRequestFilter;
import trip.adapter.web.TripController;
import trip.application.agent.AgentContext;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ModelGateway;
import trip.application.agent.RunLimits;
import trip.application.executor.TripChatExecutor;
import trip.application.memory.MemoryModelGateway;
import trip.application.port.IntentModelGateway;
import trip.application.port.RunRegistry;
import trip.application.port.SessionGateway;
import trip.application.service.TripSessionService;
import trip.application.tool.ToolExecutorFactory;
import trip.bootstrap.TripProperties;
import trip.client.api.SessionService;
import trip.client.api.TripChatService;
import trip.client.dto.ChatCmd;
import trip.client.dto.ChatSession;
import trip.domain.booking.BookingDecision;
import trip.domain.gateway.TravelGateway;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.infrastructure.llm.LangChain4jIntentGateway;
import trip.infrastructure.llm.LlmMemoryGateway;
import trip.infrastructure.llm.ModelConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.*;

class SpringProfilesTest {
    @TempDir Path home;

    private ConfigurableApplicationContext boot(String... overrides) {
        return boot(WebApplicationType.NONE, overrides);
    }

    private ConfigurableApplicationContext boot(WebApplicationType mode, String... overrides) {
        SpringApplication app = new SpringApplication(Main.class);
        app.setWebApplicationType(mode);
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        app.setEnvironment(env);
        ArrayList<String> args = new ArrayList<>(List.of("--trip.home=" + home, "--spring.config.location=classpath:/application.yml",
                "--logging.level.root=OFF"));
        args.addAll(List.of(overrides));
        return app.run(args.toArray(String[]::new));
    }

    @Test void defaultProfileLoadsLocalSecretAndUsesRuntimeDatabasePath() throws Exception {
        Files.writeString(home.resolve(".env"), "TRIP_API_KEY=private-sample\n");
        try (ConfigurableApplicationContext ctx = boot()) {
            TripProperties props = ctx.getBean(TripProperties.class);
            assertEquals(home.resolve(".data/trips-learning.db"), props.getDatabase());
            assertEquals(Duration.ofSeconds(90), props.getLlm().getReadTimeout());
            assertEquals(8766, ctx.getEnvironment().getProperty("server.port", Integer.class));
            ModelConfig model = ctx.getBean(ModelConfig.class);
            assertEquals("model-glm-5.4", model.getModel());
            assertEquals("private-sample",model.getKey());
            assertFalse(props.toString().contains("private-sample"));
            assertNotNull(ctx.getBean(TripChatService.class));
            assertTrue(ctx.getBeansOfType(SessionService.class).isEmpty());
            assertFalse(Files.exists(props.getDatabase()));
        }
    }

    @Test void nonWebContextExposesOneGatewayPerPortWithoutWebStorage() throws Exception {
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=test")) {
            assertSame(ctx.getBean("modelGateway"), ctx.getBean(ModelGateway.class));
            assertSame(ctx.getBean("intentModel"), ctx.getBean(IntentModelGateway.class));
            assertSame(ctx.getBean("memoryModel"), ctx.getBean(MemoryModelGateway.class));
            TravelGateway travel = ctx.getBean(TravelGateway.class);
            assertSame(ctx.getBean("travelGateway"), travel);
            TicketQuery query = TicketQuery.from(TeachingScenario.trip());
            TicketAvailability ticket = travel.tickets(query);
            assertEquals(query, ticket.getQuery());
            assertTrue(ticket.isAvailable());
            assertFalse(ticket.isReserved());
            assertTrue(ctx.getBeansOfType(SessionGateway.class).isEmpty());
            assertTrue(ctx.getBeansOfType(RunRegistry.class).isEmpty());
            assertTrue(ctx.getBeansOfType(TripController.class).isEmpty());
            assertTrue(ctx.getBeansOfType(LocalRequestFilter.class).isEmpty());
            assertFalse(Files.exists(home.resolve(".data")));
        }
    }

    @Test void testProfileIgnoresOnlineEnvironmentAndSeparatesStorage() throws Exception {
        Files.writeString(home.resolve(".env"), "TRIP_API_KEY=private-sample\nTRIP_MODEL=online-only\n");
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=test", "--TRIP_API_KEY=online-key",
                "--TRIP_BASE_URL=https://online.invalid", "--TRIP_MODEL=online", "--TRIP_DB_PATH=/unrelated")) {
            TripProperties props = ctx.getBean(TripProperties.class);
            ModelConfig model = ctx.getBean(ModelConfig.class);
            assertEquals("127.0.0.1",model.getEndpoint().getHost());
            assertEquals("local-test",model.getKey());
            assertNotEquals("online-only",model.getModel());
            assertEquals(home.resolve(".data/trips-learning-test.db"), props.getDatabase());
            assertFalse(Files.exists(home.resolve(".data")));
        }
    }

    @Test void overridesBindToRealApplicationBeans() {
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=test", "--TRIP_TEST_MODEL=demo",
                "--TRIP_TEST_INTENT_MODEL=fast", "--TRIP_TEST_INTENT_INITIAL_OUTPUT=1200",
                "--TRIP_TEST_BASE_URL=http://localhost:9888/mock/v1", "--TRIP_TEST_API_KEY=temporary",
                "--TRIP_TEST_DB_PATH="+home.resolve("custom.db"), "--trip.context.tokens=24000",
                "--trip.output.tokens=4096", "--trip.port=9010", "--trip.llm.connect-timeout=750ms",
                "--trip.intent.json=false", "--trip.summary.json=false")) {
            TripProperties props = ctx.getBean(TripProperties.class);
            assertEquals(home.resolve("custom.db"),props.getDatabase());
            assertEquals(750, props.getLlm().getConnectTimeout().toMillis());
            assertEquals(9010, ctx.getEnvironment().getProperty("server.port", Integer.class));
            assertEquals(24000-4096-2048,ctx.getBean(ContextBudgetManager.class).getInputLimit());
            assertFalse(ctx.getBean(LangChain4jIntentGateway.class).isJsonMode());
            assertFalse(ctx.getBean(LlmMemoryGateway.class).isJsonMode());
            ModelConfig model = ctx.getBean(ModelConfig.class);
            assertEquals("demo",model.getModel());
            assertEquals("fast", props.getLlm().getIntentModel());
            assertEquals("demo", props.getLlm().getMemoryModel());
            assertEquals(1200, props.getLlm().getIntentInitialOutput().intValue());
            assertEquals(model.getModel(),ctx.getBean(trip.application.port.ModelOptions.class).getModel());
            assertEquals("temporary",model.getKey());
            assertEquals("http://localhost:9888/mock/v1/chat/completions",model.getEndpoint().toString());
        }
    }

    @Test void prodAliasUsesOnlineSettingsAndRejectsMixedProfiles() {
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=prod","--TRIP_API_KEY=fake","--TRIP_MODEL=online-model")) {
            assertEquals("online-model",ctx.getBean(ModelConfig.class).getModel());
        }
        RuntimeException error=assertThrows(RuntimeException.class,
                () -> boot("--spring.profiles.active=online,test","--TRIP_API_KEY=fake"));
        Throwable cause=error;
        while (cause.getCause()!=null) cause=cause.getCause();
        assertTrue(cause.getMessage().contains("不能同时启用"));
    }

    @Test void localUseCasesAndPublicJavaContractsShareTheSameServices() throws Exception {
        try (ConfigurableApplicationContext ctx = boot(WebApplicationType.SERVLET, "--spring.profiles.active=test", "--server.port=0",
                "--trip.database=" + home.resolve("contract.db"))) {
            assertSame(ctx.getBean("tripController"), ctx.getBean(TripController.class));
            assertSame(ctx.getBean("localRequestFilter"), ctx.getBean(LocalRequestFilter.class));
            assertSame(ctx.getBean("sessionGateway"), ctx.getBean(SessionGateway.class));
            assertSame(ctx.getBean("runRegistry"), ctx.getBean(RunRegistry.class));
            assertEquals(home.resolve("contract.db"), ctx.getBean("sessionDatabase"));
            assertEquals(home.resolve("contract.db.checkpoints.db"), ctx.getBean("checkpointDatabase"));
            TripChatService externalChat = ctx.getBean(TripChatService.class);
            SessionService externalSessions = ctx.getBean(SessionService.class);
            TripSessionService application = ctx.getBean(TripSessionService.class);
            assertSame(ctx.getBean(TripChatExecutor.class), externalChat);
            assertSame(application, externalSessions);

            ChatSession session = externalSessions.create();
            assertEquals(session.getId(), application.session(session.getId()).getId());
            assertThrows(BizException.class, () -> application.prepareMessage(session.getId(), 1, "对话版本过期"));
            ChatCmd invalid = new ChatCmd(session.getSnapshot(), "确认", new BookingDecision("unknown", true));
            assertThrows(BizException.class, () -> externalChat.execute(invalid, event -> fail("无效确认不能触发规划")));
            assertEquals(0, externalSessions.get(session.getId()).getVersion());
        }
    }

    @Test void toolCacheBelongsToTheTurnEvenWhenTheFactoryIsShared() {
        try (ConfigurableApplicationContext spring = boot("--spring.profiles.active=test")) {
            ToolExecutorFactory tools = spring.getBean(ToolExecutorFactory.class);
            AgentContext first = OfflineBeans.context(TeachingScenario.planned(), event -> {});
            AgentContext second = OfflineBeans.context(TeachingScenario.planned(), event -> {});
            ToolExecutionRequest query = ToolExecutionRequest.builder()
                    .id("lookup").name("search_hotels").arguments("{}").build();
            tools.create(first).execute(query);
            assertEquals(2, first.getSearch().getHotels().size());
            assertTrue(second.getSearch().getHotels().isEmpty());
            tools.create(second).execute(query);
            assertFalse(second.getTracker().isCacheHit());
            tools.create(first).execute(query);
            assertTrue(first.getTracker().isCacheHit());
        }
    }

    @Test void modelAndReadWorkersAreIsolatedAndCloseWithTheirOwnContext() throws Exception {
        ExecutorService model;
        ExecutorService tools;
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=test")) {
            model = ctx.getBean("agentModelExecutor", ExecutorService.class);
            tools = ctx.getBean("agentToolExecutor", ExecutorService.class);
            assertNotSame(model, tools);
            assertEquals("model",model.submit(() -> "model").get());
            assertEquals("read",tools.submit(() -> "read").get());
        }
        assertTrue(model.isShutdown());
        assertTrue(tools.isShutdown());
        try (ConfigurableApplicationContext fresh = boot("--spring.profiles.active=test")) {
            assertFalse(fresh.getBean("agentModelExecutor",ExecutorService.class).isShutdown());
            assertFalse(fresh.getBean("agentToolExecutor",ExecutorService.class).isShutdown());
        }
    }

    @Test void invalidModelTimeoutIsRejectedDuringGatewayInitialization() {
        RuntimeException failure = assertThrows(RuntimeException.class, () ->
                boot("--spring.profiles.active=test", "--trip.llm.connect-timeout=0ms"));
        Throwable cause = failure;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().contains("模型超时必须是正的毫秒数"), cause::getMessage);
    }

    @Test void rejectsToolQuotaAboveTheInjectedTurnLimitAtStartup() {
        RuntimeException failure = assertThrows(RuntimeException.class, () ->
                boot("--spring.profiles.active=test", "--trip.execution.tool-limits[check_tickets]=9999"));
        Throwable cause = failure;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().contains("单工具额度超过本轮工具总次数上限"), cause::getMessage);
    }

    @Test void bindsSharedExecutionBudgetAndToolNames() {
        try (ConfigurableApplicationContext ctx = boot("--spring.profiles.active=test","--trip.execution.tokens=45000")) {
            RunLimits limits = ctx.getBean(TripProperties.class).getExecution();
            assertSame(limits, ctx.getBean(RunLimits.class));
            assertEquals(1, ctx.getBeansOfType(trip.application.agent.AgentLoop.class).size());
            assertEquals(1, ctx.getBeansOfType(TripChatService.class).size());
            assertSame(ctx.getBean(TripChatExecutor.class),ctx.getBean(TripChatService.class));
            assertEquals(45000, limits.getTokens());
            assertEquals(3, limits.getToolLimits().get("check_tickets"));
            assertEquals(8, limits.getToolLimits().get("evaluate_itinerary"));
            assertEquals(Duration.ofMinutes(5), limits.getTimeout());
        }
    }
}
