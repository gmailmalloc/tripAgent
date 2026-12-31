package trip;

import dev.langchain4j.data.message.AiMessage;
import trip.application.agent.ContextBudgetManager;
import trip.application.executor.ChatCmdExe;
import trip.client.dto.*;
import trip.domain.booking.*;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.TripEvaluationService;
import trip.domain.ticket.*;
import trip.domain.trip.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public final class TeachingScenario {
    private TeachingScenario() {}

    public static Trip trip() {
        return Trip.empty().update(new TripChanges("杭州", java.time.LocalDate.of(2027,4,16), 3, 2, 800, "特展", 2))
                .withSchedule(List.of(new DayPlan(1,List.of("西湖","河坊街")),
                        new DayPlan(2,List.of("特展")), new DayPlan(3,List.of("龙井村"))));
    }

    public static AgentSnapshot planned() {
        Trip t = trip();
        return new AgentSnapshot(new AgentSnapshot.State(t,TripEvaluationService.evaluate(OfflineBeans.policy(), t,HotelTier.ECONOMY),
                OfflineBeans.policy().check(TicketQuery.from(t)),null,List.of()),null);
    }

    public static BookingQuote quote(AgentSnapshot input) {
        AgentSnapshot.State s = input.getState();
        return Booking.open(s.restoreTrip().bookableSnapshot(OfflineBeans.policy()),
                OfflineBeans.policy().getQuoteSeconds(), s.getOrder(), input.getPending()).getQuote();
    }

    static AgentResult play(AgentSnapshot input, HangzhouRecording.Turn turn) throws Exception {
        Deque<HangzhouRecording.Step> steps = new ArrayDeque<>(turn.getSteps());
        ChatCmdExe chat = OfflineBeans.chat((request, emit) -> {
            String role = ((dev.langchain4j.data.message.SystemMessage)request.messages().get(0)).text();
            if (role.startsWith("你负责旅行记忆")) return AiMessage.from("{\"operations\":[]}");
            HangzhouRecording.Step step = steps.remove();
            assertEquals(step.getStage().equals("intent"), role.startsWith("你是旅行意图"));
            if ("intent".equals(step.getStage())) {
                assertTrue(request.toolSpecifications()==null || request.toolSpecifications().isEmpty());
                String response = step.getText();
                if (response.contains("$mother")) {
                    String id = input.getState().getSummary().getMemory().getFacts().stream()
                            .filter(f -> f.getSubject().equals("妈妈")).findFirst().orElseThrow().getId();
                    response = response.replace("$mother",id);
                }
                return AiMessage.from(response);
            }
            step.getCalls().forEach(call -> assertTrue(request.toolSpecifications().stream()
                    .anyMatch(tool -> tool.name().equals(call.getName())), call.getName()));
            return step.answer();
        }, OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults());
        BookingDecision decision = turn.getApproved()==null ? null :
                new BookingDecision(input.getPending().getQuoteId(),turn.getApproved());
        AgentResult result = chat.handle(input,turn.getText(),decision,e -> {});
        assertTrue(steps.isEmpty());
        return result;
    }
}
