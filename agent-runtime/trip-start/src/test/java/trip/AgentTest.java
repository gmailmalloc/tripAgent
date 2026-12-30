package trip;

import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import trip.application.agent.ContextBudgetManager;
import trip.client.dto.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AgentTest {
    static AgentResult replay(AgentSnapshot start, String text, AiMessage... replies) throws Exception {
        Deque<AiMessage> queue=new ArrayDeque<>(List.of(replies));
        AgentResult result=OfflineBeans.chat((req,e)->queue.remove(),OfflineBeans.travel(OfflineBeans.policy()::check),
                ContextBudgetManager.defaults()).handle(start,text,null,e->{});
        assertTrue(queue.isEmpty());
        return result;
    }

    @Test void incompletePlanClarifiesAndPreservesCity() throws Exception {
        AgentResult result=replay(AgentSnapshot.empty(),"帮我规划杭州旅行",
                AiMessage.from("{\"type\":\"CREATE_TRIP\",\"changes\":{\"destination\":\"杭州\"},\"evidence\":[{\"field\":\"DESTINATION\",\"effect\":\"ALLOW\",\"source\":\"帮我规划杭州旅行\",\"value\":\"杭州\"}]}"));
        assertEquals("CLARIFY",result.getSteps().get(0).getResult());
        assertEquals("杭州",result.getSnapshot().getState().getTrip().getDestination());
        assertTrue(result.getReply().contains("人数"));
    }

    @Test void invalidIntentHasOnlyOneRetry() throws Exception {
        AgentResult result=replay(AgentSnapshot.empty(),"你好",AiMessage.from("broken"),AiMessage.from("broken"));
        assertTrue(result.getReply().contains("未修改"));
        assertEquals("CLARIFY",result.getSteps().get(0).getResult());
    }

    @Test void truncatedIntentCannotChangeTripOrLeaveAHalfFinishedTurn() throws Exception {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        AgentSnapshot prior = TeachingScenario.planned();
        AgentResult result = OfflineBeans.chat((r,emit) -> {
            calls.incrementAndGet();
            throw new BizException(502, "输出截断", BizException.Kind.OUTPUT_LIMIT);
        }, OfflineBeans.travel(q -> fail("不得查票")), ContextBudgetManager.defaults())
                .handle(prior,"重新规划",null,e -> {});
        assertEquals(2,calls.get());
        assertEquals("CLARIFY",result.getSteps().get(0).getResult());
        assertEquals(prior.getState().getTrip(),result.getSnapshot().getState().getTrip());
        assertEquals(prior.getState().getPlan(),result.getSnapshot().getState().getPlan());
        assertNull(result.getSnapshot().getPending());
    }

    @Test void readOnlyAnswerMustUseCurrentPrices() throws Exception {
        AgentResult result=replay(TeachingScenario.planned(),"还有多少预算",
                AiMessage.from("{\"type\":\"QUERY\",\"queries\":[\"REMAINING\"]}"));
        assertTrue(result.getReply().contains("剩余 160"));
    }

    @Test void restaurantRecommendationCanStartWithoutItinerary() throws Exception {
        AgentResult result=replay(AgentSnapshot.empty(),"推荐杭州的素食饭店",
                AiMessage.from("{\"type\":\"RECOMMEND_FOOD\",\"changes\":{\"destination\":\"杭州\"},\"dining_preference\":\"素食\",\"evidence\":[{\"field\":\"DESTINATION\",\"effect\":\"ALLOW\",\"source\":\"推荐杭州的素食饭店\",\"value\":\"杭州\"}]}"),
                AiMessage.from(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("food")
                        .name("find_restaurants").arguments("{}").build()),AiMessage.from("推荐"));
        AgentSnapshot.State state = result.getSnapshot().getState();
        assertTrue(state.getTrip().getSchedule().isEmpty());
        assertEquals("龙井豆腐",state.getRestaurants().get(0).getSpecialty());
        assertNull(state.getPlan());
        assertNull(state.getTicket());
    }
}
