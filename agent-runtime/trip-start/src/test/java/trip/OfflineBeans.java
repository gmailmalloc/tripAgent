package trip;

import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.CommonAnnotationBeanPostProcessor;
import trip.application.agent.AgentContext;
import trip.application.agent.AgentLoop;
import trip.application.agent.CompletionPolicy;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ContextManagerFactory;
import trip.application.agent.ExecutionBudget;
import trip.application.agent.ExecutionBudgetFactory;
import trip.application.agent.ModelGateway;
import trip.application.agent.ModelInvoker;
import trip.application.agent.ResultValidator;
import trip.application.agent.RunLimits;
import trip.application.config.AgentSettings;
import trip.application.executor.BookingDecisionCmdExe;
import trip.application.executor.ChatCmdExe;
import trip.application.graph.TravelGraphRunner;
import trip.application.intent.IntentRecognitionService;
import trip.application.intent.IntentValidator;
import trip.application.memory.MemoryModelGateway;
import trip.application.memory.SummaryPolicy;
import trip.application.routing.ExecutionRouter;
import trip.application.tool.ReadBatch;
import trip.application.tool.ToolExecutor;
import trip.application.tool.ToolExecutorFactory;
import trip.application.workflow.BookingWorkflow;
import trip.application.workflow.QueryWorkflow;
import trip.application.workflow.WorkflowExecutor;
import trip.bootstrap.AgentRuntimeConfiguration;
import trip.bootstrap.TripProperties;
import trip.client.dto.AgentEvent;
import trip.client.dto.AgentSnapshot;
import trip.domain.gateway.TravelGateway;
import trip.domain.planning.TravelPolicy;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.infrastructure.gatewayimpl.SimulatedTravelGateway;
import trip.infrastructure.llm.ChatCompletions;
import trip.infrastructure.llm.LangChain4jIntentGateway;
import trip.infrastructure.llm.LlmMemoryGateway;
import trip.infrastructure.llm.ModelConfig;
import trip.infrastructure.persistence.SessionStore;

import java.nio.file.Path;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 离线回放由 Spring 完成依赖注入与初始化，避免启动 Web 容器或读取线上凭据。
 */
public final class OfflineBeans {
    private static final trip.infrastructure.gatewayimpl.SimulationCatalog CATALOG =
            trip.infrastructure.gatewayimpl.SimulationCatalog.load();

    public static TravelPolicy policy() { return CATALOG.getPolicy(); }
    private OfflineBeans() {}

    private static final AnnotationConfigApplicationContext SHARED = sharedContext();

    private static AnnotationConfigApplicationContext sharedContext() {
        AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(AgentRuntimeConfiguration.class, ReadBatch.class,
                        SummaryPolicy.class, BookingWorkflow.class, BookingDecisionCmdExe.class);
        context.registerShutdownHook();
        return context;
    }

    public static AgentSettings settings() { return SHARED.getBean(AgentSettings.class); }

    public static ExecutionBudget budget(RunLimits limits, ExecutionBudget.Image saved) {
        return budgets(limits).create(saved);
    }

    static ExecutionBudgetFactory budgets(RunLimits limits) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("runLimits", limits);
        return factory.createBean(ExecutionBudgetFactory.class);
    }

    public static AgentContext context(AgentSnapshot snapshot, Consumer<AgentEvent> emit) {
        return new AgentContext(policy(), snapshot, emit, budget(RunLimits.defaults(), null));
    }

    public static ToolExecutor tools(AgentContext context, TravelGateway suppliers) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("travelGateway", suppliers);
        return factory.createBean(ToolExecutorFactory.class).create(context);
    }

    public static SummaryPolicy summaryPolicy() { return SHARED.getBean(SummaryPolicy.class); }

    public static BookingDecisionCmdExe bookingDecisions() { return SHARED.getBean(BookingDecisionCmdExe.class); }

    public static ContextManagerFactory contexts(ContextBudgetManager budget, MemoryModelGateway summaries) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("contextBudget", budget);
        factory.registerSingleton("memoryModel", summaries);
        return factory.createBean(ContextManagerFactory.class);
    }

    private static DefaultListableBeanFactory factory() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory(SHARED.getBeanFactory());
        CommonAnnotationBeanPostProcessor annotations = new CommonAnnotationBeanPostProcessor();
        annotations.setBeanFactory(factory);
        factory.addBeanPostProcessor(annotations);
        factory.registerSingleton("catalog", CATALOG);
        factory.registerSingleton("policy", policy());
        factory.registerSingleton("modelOptions", new TripProperties.Llm("http://localhost", settings().getOfflineModel(), "mock",
                Duration.ofSeconds(10), Duration.ofSeconds(90), true, true, null, null, null, null, null));
        return factory;
    }

    public static ChatCmdExe chat(ModelGateway model, TravelGateway suppliers, ContextBudgetManager budget) {
        return chat(model, suppliers, budget, RunLimits.defaults());
    }

    public static ChatCmdExe chat(ModelGateway model, TravelGateway suppliers, ContextBudgetManager budget, RunLimits limits) {
        return agentFactory(model, suppliers, budget, limits).createBean(ChatCmdExe.class);
    }

    /**
     * 仅替换恢复进程使用的供给策略，原检查点仍来自默认目录。
     */
    static ChatCmdExe chatWithPolicy(ModelGateway model, TravelPolicy current) {
        DefaultListableBeanFactory factory = agentFactory(model, travel(current::check),
                ContextBudgetManager.defaults(), RunLimits.defaults());
        factory.destroySingleton("policy");
        factory.registerSingleton("policy", current);
        return factory.createBean(ChatCmdExe.class);
    }

    /**
     * 在测试实例中单独收紧首次意图抽取，避免修改共享配置。
     */
    static ChatCmdExe chatWithIntentLimit(ModelGateway model, int firstLimit) {
        DefaultListableBeanFactory factory = agentFactory(model, travel(policy()::check),
                ContextBudgetManager.defaults(), RunLimits.defaults());
        factory.destroySingleton("modelOptions");
        factory.registerSingleton("modelOptions", new TripProperties.Llm("http://localhost", settings().getOfflineModel(),
                "mock", Duration.ofSeconds(10), Duration.ofSeconds(90), true, true, null, null, firstLimit, null, null));
        return factory.createBean(ChatCmdExe.class);
    }

    static AgentLoop loop(ModelGateway model) {
        return agentFactory(model, travel(policy()::check), ContextBudgetManager.defaults(), RunLimits.defaults())
                .getBean(AgentLoop.class);
    }

    private static DefaultListableBeanFactory agentFactory(ModelGateway model, TravelGateway suppliers,
                                                           ContextBudgetManager budget, RunLimits limits) {
        DefaultListableBeanFactory factory = modelFactory(model, budget);
        factory.registerSingleton("travelGateway", suppliers);
        factory.registerSingleton("runLimits", limits);
        for (Class<?> type : new Class<?>[]{LangChain4jIntentGateway.class, IntentRecognitionService.class,
                IntentValidator.class, LlmMemoryGateway.class, ExecutionRouter.class, QueryWorkflow.class,
                ContextManagerFactory.class, ExecutionBudgetFactory.class,
                CompletionPolicy.class, ResultValidator.class, ToolExecutorFactory.class,
                WorkflowExecutor.class, AgentLoop.class, TravelGraphRunner.class}) {
            RootBeanDefinition definition = new RootBeanDefinition(type);
            factory.registerBeanDefinition(type.getName(), definition);
        }
        return factory;
    }

    public static SimulatedTravelGateway travel(Function<TicketQuery, TicketAvailability> check) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("ticketLookup", check);
        return factory.createBean(SimulatedTravelGateway.class);
    }

    private static DefaultListableBeanFactory modelFactory(ModelGateway model, ContextBudgetManager budget) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("modelGateway", model);
        factory.registerSingleton("contextBudget", budget);
        factory.registerBeanDefinition("modelInvoker", new RootBeanDefinition(ModelInvoker.class));
        return factory;
    }

    static ModelInvoker invoker(ModelGateway model, ContextBudgetManager budget) {
        return modelFactory(model, budget).getBean(ModelInvoker.class);
    }

    public static LlmMemoryGateway memory(ModelGateway model, ContextBudgetManager budget) {
        return modelFactory(model, budget).createBean(LlmMemoryGateway.class);
    }

    public static trip.infrastructure.checkpoint.SQLiteRunRegistry runs(Path path) {
        DefaultListableBeanFactory factory=factory();
        factory.registerSingleton("checkpointDatabase",path);
        return factory.createBean(trip.infrastructure.checkpoint.SQLiteRunRegistry.class);
    }

    public static SessionStore store(Path path) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("sessionDatabase", path);
        return factory.createBean(SessionStore.class);
    }

    public static ChatCompletions model(ModelConfig config) {
        DefaultListableBeanFactory factory = factory();
        factory.registerSingleton("modelConfig", config);
        return factory.createBean(ChatCompletions.class);
    }
}
