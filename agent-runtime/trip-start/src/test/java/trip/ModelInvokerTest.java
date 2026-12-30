package trip;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import trip.BizException.Kind;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ExecutionBudget.Image;
import trip.application.agent.ExecutionBudget;
import trip.application.agent.ModelGateway;
import trip.application.agent.ModelInvoker;
import trip.application.agent.RunLimits;
import trip.client.dto.AgentEvent;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ModelInvokerTest {
    private final ContextBudgetManager estimator = ContextBudgetManager.defaults();
    private final ChatRequest request = ChatRequest.builder().modelName("glm")
            .messages(UserMessage.from("杭州")).maxOutputTokens(1024).responseFormat(ResponseFormat.JSON).build();

    private int promptTokens() {
        return estimator.estimateRequest(request, OfflineBeans.settings());
    }

    @Test void inputAndOutputShareBudgetAcrossAllStagesAndRestarts() throws Exception {
        int input = promptTokens();
        RunLimits limits = new RunLimits(Duration.ofMinutes(1), input + 15, 20, Map.of());
        ExecutionBudget budget = OfflineBeans.budget(limits, null);
        ModelInvoker invoker = OfflineBeans.invoker((allocated, emit) -> {
            assertEquals(15, allocated.maxOutputTokens());
            assertEquals(ResponseFormat.JSON, allocated.responseFormat());
            return AiMessage.from("完成");
        }, estimator);
        AiMessage reply = invoker.invoke(request, budget);
        Image used = budget.getImage();
        assertEquals(input, used.getInputTokens());
        assertEquals(estimator.estimateTokenCountInMessage(reply), used.getOutputTokens());
        ExecutionBudget resumed = OfflineBeans.budget(limits, used);
        ModelInvoker next = OfflineBeans.invoker((r, emit) -> fail("额度不足不能发出请求"), estimator);
        BizException error = assertThrows(BizException.class, () -> next.invoke(request, resumed));
        assertEquals(Kind.TURN_LIMIT, error.getKind());
        assertEquals(1, resumed.getImage().getRequests());
    }

    @Test void supplierUsageOverridesEstimateAndConstrainsNextRequest() throws Exception {
        RunLimits limits = new RunLimits(Duration.ofMinutes(2), promptTokens() + 750, 20, Map.of());
        ExecutionBudget budget = OfflineBeans.budget(limits, null);
        ModelGateway gateway = new ModelGateway() {
            @Override public AiMessage complete(ChatRequest input, Consumer<AgentEvent> emit) { return fail(); }

            @Override public Response exchange(ChatRequest input, Consumer<AgentEvent> emit, long remaining) {
                assertEquals(750, input.maxOutputTokens());
                return new Response(AiMessage.from("结束"), new Usage(500, 250));
            }
        };
        ModelInvoker invoker = OfflineBeans.invoker(gateway, estimator);
        invoker.invoke(request, budget);
        assertEquals(500, budget.getImage().getInputTokens());
        assertEquals(250, budget.getImage().getOutputTokens());
        BizException error = assertThrows(BizException.class, () -> invoker.invoke(request, budget));
        assertEquals(Kind.TURN_LIMIT, error.getKind());
        assertEquals(1, budget.getImage().getRequests());
    }

    @Test void truncatedOutputUsesTheEntireAllocatedAllowance() {
        int input = promptTokens();
        RunLimits limits = new RunLimits(Duration.ofMinutes(1), input + 20, 2, Map.of());
        ExecutionBudget budget = OfflineBeans.budget(limits, null);
        ModelInvoker invoker = OfflineBeans.invoker((r, emit) -> {
            throw new BizException(502, "输出截断", Kind.OUTPUT_LIMIT);
        }, estimator);
        BizException error = assertThrows(BizException.class, () -> invoker.invoke(request, budget));
        assertEquals(Kind.TURN_LIMIT, error.getKind());
        assertEquals(input, budget.getImage().getInputTokens());
        assertEquals(20, budget.getImage().getOutputTokens());
    }

    @Test void onlyTransientFailuresRetryOnceWithinTheSameAllowance() throws Exception {
        ExecutionBudget budget = OfflineBeans.budget(RunLimits.defaults(), null);
        AtomicInteger calls = new AtomicInteger();
        ModelInvoker invoker = OfflineBeans.invoker((r, emit) -> {
            if (calls.incrementAndGet() == 1) throw new BizException(502, "临时不可用", Kind.TRANSIENT);
            return AiMessage.from("成功");
        }, estimator);
        assertEquals("成功", invoker.invoke(request, budget).text());
        assertEquals(2, budget.getImage().getRequests());
        assertEquals(2L * promptTokens(), budget.getImage().getInputTokens());
        for (Kind kind : List.of(Kind.CONFIGURATION, Kind.RATE_LIMIT, Kind.PROTOCOL)) {
            calls.set(0);
            ModelInvoker failing = OfflineBeans.invoker((r, emit) -> {
                calls.incrementAndGet();
                throw new BizException(502, "失败", kind);
            }, estimator);
            BizException error = assertThrows(BizException.class, () -> failing.invoke(request, budget));
            assertEquals(kind, error.getKind());
            assertEquals(1, calls.get());
        }
    }

    @Test void hangingModelIsInterruptedAtTheTurnDeadline() throws InterruptedException {
        promptTokens();
        CountDownLatch cancelled = new CountDownLatch(1);
        ModelInvoker invoker = OfflineBeans.invoker((r, emit) -> {
            try {
                new CountDownLatch(1).await();
                return fail();
            } finally {
                cancelled.countDown();
            }
        }, estimator);
        RunLimits limits = new RunLimits(Duration.ofMillis(450), 10000, 8, Map.of());
        ExecutionBudget budget = OfflineBeans.budget(limits, null);
        BizException failure = assertThrows(BizException.class, () -> invoker.invoke(request, budget));
        assertEquals(Kind.TURN_LIMIT, failure.getKind());
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
    }
}
