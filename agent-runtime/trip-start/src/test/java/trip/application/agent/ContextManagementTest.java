package trip.application.agent;

import org.junit.jupiter.api.Test;
import trip.BizException;
import trip.OfflineBeans;
import trip.client.dto.*;
import trip.client.json.Json;
import trip.domain.memory.MemoryPatch;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ContextManagementTest {
    @Test void noUnboundedHistoryOrOrphanedAssistantReply() throws Exception {
        List<AgentSnapshot.HistoryMessage> history=new ArrayList<>();
        for (int i=0;i<24;i++) {
            history.add(new AgentSnapshot.HistoryMessage("human","我的问题"+i));
            history.add(new AgentSnapshot.HistoryMessage("ai","回答"+i));
        }
        AgentContext state=OfflineBeans.context(new AgentSnapshot(new AgentSnapshot.State(null,null,null,null,history),null),e->{});
        ContextManagerFactory contexts = OfflineBeans.contexts(ContextBudgetManager.defaults(),
                (inputs, facts, correction, resources) -> new MemoryPatch(List.of()));
        ContextManager memory = contexts.create(state, "继续", "test", null);
        assertTrue(memory.getImage().getRecentCount()<=20);
        assertEquals(0,memory.getImage().getRecentCount()%2);
        ContextManager.Image saved=Json.read(Json.stringify(memory.getImage()),ContextManager.Image.class);
        assertEquals(memory.getImage().getHistoryStart(),saved.getHistoryStart());
        assertEquals(48,state.getHistory().size());
    }
    @Test void oversizedRequiredInputsNeverReachModel() {
        assertThrows(BizException.class,()->trip.OfflineBeans.chat((r,e)->fail(),trip.OfflineBeans.travel(q->fail()),
                new ContextBudgetManager(500,340,120,20,20,20)).handle(AgentSnapshot.empty(),"杭州",null,e->{}));
    }
}
