package trip.application.memory;

import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.OfflineBeans;
import trip.application.agent.*;
import trip.application.model.ChatPayload;
import trip.client.dto.AgentSnapshot.HistoryMessage;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.CompletionRequest;
import trip.client.dto.ConversationSummary;
import trip.client.json.Json;
import trip.domain.memory.*;
import trip.infrastructure.llm.LlmMemoryGateway;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;
import static trip.domain.memory.MemoryFact.*;

class SummaryPolicyTest {
    private final ContextBudgetManager budget=ContextBudgetManager.defaults();
    private final SummaryPolicy policy = OfflineBeans.summaryPolicy();
    private final ExecutionBudget resources = OfflineBeans.budget(RunLimits.defaults(), null);

    private MemoryFact fact(String evidence) {
        return new MemoryFact("id",1,"我","兴趣","茶文化",evidence,1,true);
    }

    @Test void accountsForMultipleSpansButNeverDropsQualifiers() {
        List<MemoryFact> facts=List.of(fact("我喜欢茶文化"),fact("早餐不吃辣"));
        assertEquals(MemoryCoverage.Status.FULLY_EXTRACTED,
                MemoryCoverage.inspect(1,"我喜欢茶文化，早餐不吃辣。",facts).getStatus());
        assertEquals("我想去博物馆",MemoryCoverage.inspect(1,"我喜欢茶文化，早餐不吃辣。我想去博物馆",facts).getRemaining());
        String suffix = "我喜欢茶文化仅限休假";
        assertEquals(suffix, MemoryCoverage.inspect(1,suffix,facts).getRemaining());
        String complex="我喜欢茶文化，但是只有妈妈早餐不吃辣";
        assertEquals(complex, MemoryCoverage.inspect(1,complex,facts).getRemaining());
        assertFalse(MemoryCoverage.inspect(1,"我不喜欢茶文化",List.of(fact("喜欢茶文化"))).getRemaining().isEmpty());
        /*
         * 纯查询由路由标记。未标记的混合语句必须保留完整原文。
         */
        String mixed = "我不吃辣，住宿费用多少？";
        assertEquals(mixed,MemoryCoverage.inspect(1,mixed,facts).getRemaining());
        assertFalse(MemoryCoverage.inspect(3,"我喜欢茶文化，早餐不吃辣。",facts).getRemaining().isEmpty());
    }

    @Test void persistedQueryMarkerOnlySkipsClassifiedMessages() throws Exception {
        HistoryMessage query = new HistoryMessage("human", "What about my preferences?", true);
        HistoryMessage restored = Json.read(Json.stringify(query), HistoryMessage.class);
        assertTrue(restored.isSkipMemory());
        HistoryMessage legacy = Json.read("{\"role\":\"human\",\"content\":\"一向选安静的住处\"}", HistoryMessage.class);
        assertFalse(legacy.isSkipMemory());
        HistoryConsolidator history = new HistoryConsolidator((sources, existing, correction, run) -> {
            assertEquals(Map.of(3, legacy.getContent()), sources);
            return new MemoryPatch(List.of());
        }, budget, policy, resources);
        List<HistoryMessage> rows = List.of(restored, new HistoryMessage("ai","..."), legacy);
        ConversationSummary result = history.advance(ConversationSummary.empty(0), rows, 3, false);
        assertEquals(2, result.getCoveredMessages());
        assertEquals(Map.of(3, legacy.getContent()), history.getPending());
        assertEquals(3, history.advance(result, rows, 3, true).getCoveredMessages());
    }

    @Test void waitsUntilBatchIsDueAndPreservesOriginalReferences() throws Exception {
        ArrayList<HistoryMessage> messages=new ArrayList<>();
        for (int n=0;n<4;n++){
            messages.add(new AgentSnapshot.HistoryMessage("human","备忘资料"+n));
            messages.add(new AgentSnapshot.HistoryMessage("ai","回答"));
        }
        AtomicInteger invocations=new AtomicInteger();
        HistoryConsolidator history=new HistoryConsolidator((rows, known, correction, run) -> {
            assertEquals(Set.of(1,3,5,7),rows.keySet());
            invocations.incrementAndGet();
            return new MemoryPatch(List.of());
        }, budget, policy, resources);
        ConversationSummary empty=ConversationSummary.empty(0);
        assertEquals(0,history.advance(empty,messages,2,false).getCoveredMessages());
        assertEquals(Map.of(1,"备忘资料0"),history.getPending());
        assertEquals(8,history.advance(empty,messages,8,false).getCoveredMessages());
        assertTrue(history.getPending().isEmpty());
        assertEquals(1,invocations.get());
        assertTrue(policy.due(Map.of(1,"备忘资料"),2,true,budget));
        assertTrue(policy.due(Map.of(1,"名胜古迹".repeat(500)),2,false,budget));
    }

    @Test void repeatedLengthFailureOpensCircuitAndKeepsPendingTextAcrossRestart() throws Exception {
        List<HistoryMessage> rows=MemoryTest.oldRows().getState().getMessages();
        AtomicInteger count=new AtomicInteger();
        MemoryModelGateway fail=(inputs, existing, hint, run) -> {
            if(count.getAndIncrement()==1)assertNotNull(hint);
            throw new BizException(502,"length", BizException.Kind.OUTPUT_LIMIT);
        };
        ConversationSummary s=ConversationSummary.empty(0);
        s=new HistoryConsolidator(fail, budget, policy, resources).advance(s,rows,2,true);
        assertTrue(s.isRetryPending());

        /**
         * 同轮的语义写入不能清除失败状态
         */
        s=s.advance(0,s.getMemory());
        s=Json.read(Json.stringify(s),ConversationSummary.class);
        s=new HistoryConsolidator(fail, budget, policy, resources).advance(s,rows,4,false);
        assertEquals(12,s.getDeferUntilMessage());
        HistoryConsolidator blocked=new HistoryConsolidator(fail, budget, policy, resources);
        assertEquals(0,blocked.advance(s,rows,6,false).getCoveredMessages());
        assertEquals(2,count.get());
        assertEquals(MemoryTest.LIKE,blocked.getPending().get(1));
        HistoryConsolidator ok=new HistoryConsolidator((inputs, existing, hint, run) -> new MemoryPatch(List.of()), budget, policy, resources);
        ConversationSummary done=ok.advance(s,rows,12,true);
        assertEquals(12,done.getCoveredMessages());
        assertFalse(done.isRetryPending());
    }

    @Test void lengthOnMultipleSourcesShrinksNextRequestAndUsesJsonMode() throws Exception {
        ArrayList<Integer> sizes=new ArrayList<>();
        LlmMemoryGateway gateway=OfflineBeans.memory((r,emit)->{
            CompletionRequest body = ChatPayload.request("glm", r, OfflineBeans.settings());
            assertEquals("json_object",body.getResponseFormat().getType());
            assertNull(body.getTools());
            assertFalse(fields(body).containsKey("tools"));
            int size=map(at(object(body.getMessages().get(1).getContent()), "/sources")).size();
            sizes.add(size);
            if(sizes.size()==1)throw new BizException(502,"length", BizException.Kind.OUTPUT_LIMIT);
            return AiMessage.from("{\"operations\":[]}");
        },budget);
        HistoryConsolidator history=new HistoryConsolidator(gateway, budget, policy, resources);
        ConversationSummary result=history.advance(ConversationSummary.empty(0),MemoryTest.oldRows().getState().getMessages(),4,true);
        assertEquals(List.of(2,1,1),sizes);
        assertEquals(3, resources.getImage().getRequests());
        assertEquals(4,result.getCoveredMessages());
    }
}
