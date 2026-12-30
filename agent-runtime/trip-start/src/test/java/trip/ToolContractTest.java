package trip;

import dev.langchain4j.agent.tool.*;
import org.junit.jupiter.api.Test;
import trip.application.agent.AgentContext;
import trip.application.tool.ToolExecutor;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.CompletionRequest;

import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static trip.Wire.*;

class ToolContractTest {
    @Test void onlyFivePlanningTools() {
        List<ToolSpecification> specs=ToolExecutor.specifications();
        assertEquals(Set.of("check_tickets","search_attractions","search_hotels","find_restaurants","evaluate_itinerary"),
                specs.stream().map(ToolSpecification::name).collect(Collectors.toSet()));
        for (ToolSpecification tool:specs) {
            /*
             * 校验发给模型的完整协议，包含 client 对无参工具补齐的 properties 和 required。
             */
            CompletionRequest.Tool spec = new CompletionRequest.Tool("function",tool.toJson());
            Map<String,Object> params=map(at(fields(spec),"/function/parameters"));
            assertEquals(false,params.get("additionalProperties"));
            if ("evaluate_itinerary".equals(tool.name())) {
                assertEquals(List.of("comfort","economy"),at(params,"/properties/hotel_tier/enum"));
                assertEquals(List.of("day","attractions"),at(params,"/properties/schedule/items/required"));
            } else assertTrue(map(params.get("properties")).isEmpty());
        }
    }

    @Test void cannotInvokeTradeOrInjectPrice() {
        AgentContext c=OfflineBeans.context(AgentSnapshot.empty(),e->{});
        ToolExecutor executor=OfflineBeans.tools(c,OfflineBeans.travel(OfflineBeans.policy()::check));
        for(String name:List.of("check_tickets","evaluate_itinerary","preview_quote","confirm","compare_transit")) {
            ToolExecutionRequest call=ToolExecutionRequest.builder().id("x").name(name).arguments("{\"price\":1}").build();
            assertTrue(executor.executeWithResult(call).isRejected());
        }
        assertNull(c.getOrder());
        assertNull(c.getPending());
    }
}
