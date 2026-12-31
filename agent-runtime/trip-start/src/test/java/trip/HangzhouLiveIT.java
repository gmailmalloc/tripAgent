package trip;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import trip.application.agent.ModelGateway;
import trip.application.graph.ActionData;
import trip.application.service.TripSessionService;
import trip.client.dto.AgentEvent;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ChatSession;
import trip.client.dto.ExecutionStep;
import trip.client.json.Json;
import trip.domain.booking.OrderStatus;
import trip.domain.hotel.HotelTier;
import trip.domain.memory.MemoryFact;
import trip.domain.trip.Trip;
import trip.infrastructure.llm.ChatCompletions;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.obj;
import static trip.client.api.ToolContract.*;

/**
 * 显式启用才访问已配置的模型。只使用回放中的用户输入、预期路由和审批动作。
 */
@EnabledIfSystemProperty(named = "trip.live", matches = "true")
class HangzhouLiveIT {
    private final AtomicInteger requests = new AtomicInteger();
    @TempDir Path dir;
    private volatile int turn;

    @Test void realModel() throws Exception {
        SpringApplication app = new SpringApplication(Main.class);
        app.addInitializers(ctx -> ctx.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            @Override public Object postProcessAfterInitialization(Object bean, String name) {
                return bean instanceof ChatCompletions ? new Trace((ModelGateway)bean) : bean;
            }
        }));
        try (ConfigurableApplicationContext ctx = app.run("--spring.profiles.active=online",
                "--server.port=0", "--logging.level.trip.timing=DEBUG", "--trip.home="+System.getProperty("trip.live.home",Main.runtimeHome().toString()),
                "--trip.database="+dir.resolve("live.db"), "--logging.level.root=ERROR")) {
            TripSessionService svc = ctx.getBean(TripSessionService.class);
            ChatSession session = svc.create();
            List<HangzhouRecording.Turn> turns = HangzhouRecording.turns();
            assertEquals(18,turns.size());
            /*
             * 每轮独立验证，发现偏差立即停止，防止带着错误状态继续消耗真实模型额度。
             */
            for (HangzhouRecording.Turn input : turns) {
                int count = requests.get();
                AgentSnapshot before = session.getSnapshot();
                turn++;
                long start = System.nanoTime();
                System.out.println("LIVE_START " + turn + " " + input.getText());
                if (input.getApproved()==null) {
                    svc.prepareMessage(session.getId(),session.getVersion(),input.getText())
                            .execute((type,text) -> {}).commit();
                } else {
                    assertNotNull(session.getSnapshot().getPending(), "T" + turn + " 缺少待确认报价");
                    svc.decide(session.getId(),session.getVersion(),session.getSnapshot().getPending().getQuoteId(),input.getApproved());
                }
                session=svc.get(session.getId());
                ChatSession.Message reply = session.getMessages().get(session.getMessages().size()-1);
                AgentSnapshot snap = session.getSnapshot();
                int n = turn;
                int calls = requests.get() - count;
                AgentSnapshot.State state = snap.getState();
                System.out.println("LIVE_RESULT "+Json.stringify(obj("n",turn,"expected",input.getRoute(),
                        "reply",reply.getContent(),"steps",reply.getSteps(),"trip",state.getTrip(),"plan",state.getPlan(),
                        "facts",state.getSummary().getMemory().getFacts(),"ticket",state.getTicket(),
                        "restaurants",state.getRestaurants(),"pending",snap.getPending(),"order",state.getOrder(),
                        "ms",(System.nanoTime()-start)/1000000)));
                assertAll("T" + n, () -> checkTurn(n, input, reply, before, snap, calls));
            }
            assertEquals(18,session.getVersion());
        }
    }

    private static void checkTurn(int n, HangzhouRecording.Turn input, ChatSession.Message reply,
                                  AgentSnapshot before, AgentSnapshot after, int calls) {
        List<ExecutionStep> steps = reply.getSteps();
        AgentSnapshot.State current = after.getState();
        Trip trip = current.getTrip();
        String answer = reply.getContent();
        assertEquals(input.getApproved() == null, calls > 0, "模型调用边界");
        if (input.getApproved() == null) {
            assertFalse(steps.isEmpty());
            assertEquals(input.getRoute(), steps.get(0).getResult(), answer);
        } else assertTrue(steps.isEmpty());
        List<String> tools = steps.stream().skip(1).flatMap(s -> s.getTasks().stream()).toList();
        assertEquals(n == 15 || n == 17, after.getPending() != null, "待确认报价");
        if (n != 3 && n != 9 && n != 14) assertEquals(before.getState().getTrip(), trip, "不应改变行程");
        if (n != 3 && n != 9 && n != 10 && n != 14)
            assertEquals(before.getState().getPlan(), current.getPlan(), "不应改变费用");
        if (n >= 3) {
            assertEquals("杭州", trip.getDestination());
            assertEquals("2027-04-16", trip.getStartDate().toString());
            assertEquals(3, trip.getDays());
            assertEquals(2, trip.getQty());
            assertEquals(n < 9 ? 800 : 1000, trip.getBudget());
            assertEquals(2, trip.getTicketDay());
            assertEquals(n < 14 ? "特展" : "文化馆", trip.getTicketName());
            assertEquals(3, trip.getSchedule().size());
            if (n == 14) {
                assertEquals(before.getState().getTrip().getSchedule().get(0), trip.getSchedule().get(0));
                assertEquals(before.getState().getTrip().getSchedule().get(2), trip.getSchedule().get(2));
            }
            assertTrue(current.getTicket().matches(trip) && current.getTicket().isAvailable());
            assertEquals(n < 10 ? HotelTier.ECONOMY : HotelTier.COMFORT,current.getPlan().getHotelTier());
            assertEquals(n < 10 ? 640 : 920,current.getPlan().getTotalCny());
            assertFalse(current.getTicket().isReserved());
        }
        if (n < 16) assertNull(current.getOrder());
        if (n >= 13) {
            List<MemoryFact> saved = current.getSummary().getMemory().getFacts();
            assertEquals(2,saved.size(),"撤销后不应重新生成旧口味");
            assertTrue(saved.get(0).isActive());
            assertFalse(saved.get(1).isActive());
        }
        if (n == 3 || n == 14) {
            assertEquals(Set.of(SEARCH_ATTRACTIONS, SEARCH_HOTELS, CHECK_TICKETS, EVALUATE_ITINERARY),
                    new HashSet<>(tools));
            List<String> details = steps.stream().map(ExecutionStep::getResult).toList();
            if (n == 3) {
                int first = details.indexOf("920 元，超支 120 元");
                assertTrue(first >= 0 && details.indexOf("640 元，可行") > first, details.toString());
            } else {
                int soldOut = details.indexOf("余票不足");
                int trial = details.indexOf("920 元，可行");
                assertTrue(soldOut >= 0 && trial > soldOut && details.lastIndexOf("可售，未锁票") > trial, details.toString());
            }
        } else if (n == 5 || n == 12) {
            assertEquals(List.of(FIND_RESTAURANTS), tools);
            assertEquals(2, current.getRestaurants().size());
            assertTrue(answer.contains(n == 5 ? "龙井虾仁" : "龙井豆腐"));
            if (n == 12) assertTrue(current.getRestaurants().stream().allMatch(r -> "素食".equals(r.getFlavor())));
        } else if (n == 7) {
            assertEquals(List.of(CHECK_TICKETS), tools);
            assertTrue(answer.contains("未锁票"));
        } else assertTrue(tools.isEmpty(), tools.toString());
        switch (n) {
            case 1: assertTrue(current.getSummary().getMemory().getFacts().stream()
                    .anyMatch(f -> f.isActive() && f.getValue().contains("茶文化"))); break;
            case 2:
                List<MemoryFact> initial = current.getSummary().getMemory().getFacts();
                assertEquals(2, initial.size());
                assertNotEquals(initial.get(0).getSubject(), initial.get(1).getSubject());
                assertTrue(initial.get(1).isActive() && initial.get(1).getValue().contains("清淡"));
                break;
            case 4:
                assertTrue(answer.contains("第 3 天"));
                assertTrue(trip.getSchedule().stream().allMatch(day -> day.getAttractions().stream().allMatch(answer::contains)));
                break;
            case 6: assertTrue(answer.contains("东坡肉")); break;
            case 8: assertTrue(answer.contains("剩余 160")); break;
            case 9:
                assertEquals(before.getState().getTrip().getSchedule(), trip.getSchedule());
                assertTrue(answer.contains("剩余 360")); break;
            case 11: case 13:
                List<MemoryFact> facts = current.getSummary().getMemory().getFacts();
                assertEquals(2, facts.size());
                assertTrue(facts.get(0).isActive());
                assertEquals(n == 11, facts.get(1).isActive());
                assertTrue(facts.get(1).getValue().contains("素"));
                assertEquals(before.getState().getSummary().getMemory().getFacts().get(1).getVersion() + 1,
                        facts.get(1).getVersion());
                assertEquals(before.getState().getSummary().getMemory().getFacts().get(1).getId(), facts.get(1).getId());
                break;
            case 15: case 17:
                assertEquals(920, after.getPending().getTotalCny());
                if (n == 17) assertNotEquals(before.getState().getOrder().getQuoteId(), after.getPending().getQuoteId());
                break;
            case 16: case 18:
                assertEquals(before.getPending().getQuoteId(), current.getOrder().getQuoteId());
                assertEquals(n == 16 ? OrderStatus.DECLINED : OrderStatus.CONFIRMED, current.getOrder().getStatus());
                assertEquals(n == 16 ? 0 : 920, current.getOrder().getTotalCny());
                break;
        }
    }

    private class Trace implements ModelGateway {
        private final ModelGateway model;
        Trace(ModelGateway model) { this.model=model; }
        @Override public AiMessage complete(ChatRequest request, Consumer<AgentEvent> emit) throws Exception {
            return exchange(request,emit,Long.MAX_VALUE).getMessage();
        }
        @Override public Response exchange(ChatRequest request, Consumer<AgentEvent> emit, long timeout) throws Exception {
            requests.incrementAndGet();
            long start = System.nanoTime();
            Response r;
            try {
                r = model.exchange(request, emit, timeout);
            } catch (Exception failure) {
                System.out.println("LIVE_FAILURE " + Json.stringify(obj("n", turn, "model", request.modelName(),
                        "ms", java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                        "kind", failure instanceof BizException ? ((BizException) failure).getKind()
                                : failure.getClass().getSimpleName())));
                throw failure;
            }
            long millis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            AiMessage msg=r.getMessage();
            System.out.println("LIVE_CALL "+Json.stringify(obj("n",turn,"model",request.modelName(),
                    "ms",millis,"first_token_ms",r.getFirstTokenMillis(),"max_tokens",request.maxOutputTokens(),
                    "tools",request.toolSpecifications()==null ? List.of() : request.toolSpecifications().stream().map(t->t.name()).toList(),
                    "text",msg.text(),"calls",ActionData.from(msg).getCalls(),"usage",r.getUsage())));
            return r;
        }
    }
}
