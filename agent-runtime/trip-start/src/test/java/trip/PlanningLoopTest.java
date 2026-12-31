package trip;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import java.util.stream.Collectors;
import static trip.client.api.ToolContract.*;
import org.junit.jupiter.api.Test;
import trip.application.agent.ContextBudgetManager;
import trip.client.dto.*;
import trip.domain.hotel.HotelTier;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PlanningLoopTest {
    private static List<AiMessage> steps() throws Exception {
        List<AiMessage> steps=new ArrayList<>();
        for(HangzhouRecording.Step step:HangzhouRecording.turns().get(2).getSteps()) steps.add(step.answer());
        return steps;
    }
    private static AgentResult run(List<AiMessage> actions) throws Exception {
        return AgentTest.replay(AgentSnapshot.empty(),HangzhouRecording.turns().get(2).getText(),actions.toArray(new AiMessage[0]));
    }
    private static AiMessage call(String id,String tool,String args) {
        return AiMessage.from(ToolExecutionRequest.builder().id(id).name(tool).arguments(args).build());
    }
    /**
     * 酒店和景点的查询顺序由模型选择。菜单只提供有机会执行成功的工具。
     */
    @Test
    void toolsFollowReadinessInEitherReadOrder() throws Exception {
        for (String first : Arrays.asList(SEARCH_ATTRACTIONS, SEARCH_HOTELS)) {
            String second = SEARCH_HOTELS.equals(first) ? SEARCH_ATTRACTIONS : SEARCH_HOTELS;
            List<AiMessage> script = steps();
            script.remove(1);
            script.add(1, call("first", first, "{}"));
            script.add(2, call("second", second, "{}"));
            script.add(3, call("ticket", CHECK_TICKETS, "{}"));
            List<ChatRequest> requests = new ArrayList<>();
            String text = HangzhouRecording.turns().get(2).getText();
            AgentResult result = OfflineBeans.chatWithPolicy((request, emit) -> {
                requests.add(request);
                return script.remove(0);
            }, OfflineBeans.policy()).handle(AgentSnapshot.empty(), text, null, ignored -> {});
            assertTrue(tools(requests.get(1)).containsAll(Arrays.asList(first, second, CHECK_TICKETS)));
            assertFalse(tools(requests.get(1)).contains(EVALUATE_ITINERARY));
            assertFalse(tools(requests.get(2)).contains(EVALUATE_ITINERARY));
            assertTrue(tools(requests.get(3)).contains(EVALUATE_ITINERARY));
            assertEquals(640, result.getSnapshot().getState().getPlan().getTotalCny());
        }
    }

    private Set<String> tools(ChatRequest request) {
        return request.toolSpecifications().stream().map(tool -> tool.name()).collect(Collectors.toSet());
    }

    @Test
    void visibleReceiptsAreNotRepeatedInPlanningInput() throws Exception {
        List<AiMessage> script = steps();
        List<ChatRequest> requests = new ArrayList<>();
        OfflineBeans.chatWithPolicy((request, emit) -> {
            requests.add(request);
            return script.remove(0);
        }, OfflineBeans.policy()).handle(AgentSnapshot.empty(), HangzhouRecording.turns().get(2).getText(),
                null, ignored -> {});
        ChatRequest afterBatch = requests.get(2);
        String input = afterBatch.messages().stream().filter(UserMessage.class::isInstance)
                .map(UserMessage.class::cast).map(UserMessage::singleText).reduce((left, right) -> right).get();
        assertFalse(input.contains("ticket_required"), "景点清单已经在工具回执中");
        String evidence = afterBatch.messages().stream().filter(ToolExecutionResultMessage.class::isInstance)
                .map(ToolExecutionResultMessage.class::cast).map(ToolExecutionResultMessage::text)
                .collect(Collectors.joining());
        assertTrue(evidence.contains("ticket_required") && evidence.contains("舒适型酒店"));
    }

    /**
     * 极小的回执窗口迫使上一批工具消息一起移除，后续重排仍能从候选快照读取原始依据。
     */
    @Test
    void clippedReceiptsRestoreTheCandidateLists() throws Exception {
        List<AiMessage> script = steps();
        List<ChatRequest> requests = new ArrayList<>();
        ContextBudgetManager small = new ContextBudgetManager(32768, 8192, 2048, 5000, 1, 1000);
        OfflineBeans.chat((request, emit) -> {
            requests.add(request);
            return script.remove(0);
        }, OfflineBeans.travel(OfflineBeans.policy()::check), small)
                .handle(AgentSnapshot.empty(), HangzhouRecording.turns().get(2).getText(), null, ignored -> {});
        ChatRequest afterTrial = requests.get(3);
        assertEquals(1L, afterTrial.messages().stream().filter(ToolExecutionResultMessage.class::isInstance).count());
        String input = afterTrial.messages().stream().filter(UserMessage.class::isInstance)
                .map(UserMessage.class::cast).map(UserMessage::singleText).reduce((left, right) -> right).get();
        assertTrue(input.contains("ticket_required") && input.contains("经济型酒店"));
    }

    @Test void missingTrialGetsOneChanceToRepair() throws Exception {
        List<AiMessage> actions=steps();
        actions.add(3,AiMessage.from("已经预订，只花1元"));
        AgentResult result=run(actions);
        assertEquals(640,result.getSnapshot().getState().getPlan().getTotalCny());
        assertFalse(result.getReply().contains("已经预订"));
    }
    @Test void deterministicPriceNeverAutoDowngrades() throws Exception {
        List<AiMessage> actions=steps();
        actions.remove(3);
        actions.add(AiMessage.from("假装成功"));
        AgentResult result=run(actions);
        assertEquals(HotelTier.COMFORT,result.getSnapshot().getState().getPlan().getHotelTier());
        assertTrue(result.getReply().contains("超支 120"));
        assertNull(result.getSnapshot().getPending());
    }
    @Test void duplicateCallIdStopsBeforeSecondAction() throws Exception {
        List<AiMessage> actions=new ArrayList<>(steps().subList(0,2));
        actions.add(actions.get(1));
        assertEquals(BizException.Kind.PROTOCOL,assertThrows(BizException.class,()->run(actions)).getKind());
    }
    @Test void cannotBookViaModelTool() throws Exception {
        List<AiMessage> actions=steps();
        actions.add(1,call("unauthorized","preview_quote","{}"));
        AgentResult result=run(actions);
        assertNull(result.getSnapshot().getPending());
        assertEquals(640,result.getSnapshot().getState().getPlan().getTotalCny());
    }
    @Test void repeatedReadsStopAtStagnation() throws Exception {
        List<AiMessage> actions=new ArrayList<>(steps().subList(0,1));
        for(int n=1;n<=3;n++) actions.add(call("a"+n,"search_hotels","{}"));
        assertTrue(run(actions).getReply().contains("继续查询没有取得新进展，已停止搜索"));
    }
    @Test void selectionRetainsFeasibleTrial() throws Exception {
        List<AiMessage> actions=steps();
        actions.add(4,call("later","evaluate_itinerary","{\"hotel_tier\":\"comfort\"}"));
        assertEquals(640,run(actions).getSnapshot().getState().getPlan().getTotalCny());
    }

    @Test void cannotDowngradeWithoutPermissionEvenWhenTheTrialIsOverBudget() throws Exception {
        List<AiMessage> actions = steps();
        String original = actions.get(0).text();
        actions.set(0, AiMessage.from(original.replace("[\"HOTEL_TIER\"]", "[]")));
        AgentResult result = run(actions);
        assertEquals(HotelTier.COMFORT,result.getSnapshot().getState().getPlan().getHotelTier());
        assertEquals(920,result.getSnapshot().getState().getPlan().getTotalCny());
        assertTrue(result.getSteps().stream().anyMatch(s -> "未授权变更酒店档次。".equals(s.getResult())));
    }

    @Test void noDowngradeWhenThePreferredHotelFits() throws Exception {
        List<AiMessage> actions=steps();
        actions.set(0,AiMessage.from(actions.get(0).text().replace("800","1000")));
        String question=HangzhouRecording.turns().get(2).getText().replace("800","1000");
        AgentResult result=AgentTest.replay(AgentSnapshot.empty(), question, actions.toArray(new AiMessage[0]));
        assertEquals(920,result.getSnapshot().getState().getPlan().getTotalCny());
        assertTrue(result.getSteps().stream().anyMatch(s -> s.getResult().contains("首选方案已满足预算")));
    }

    @Test void anotherCityAndNoPaidTicket() throws Exception {
        AgentResult result=AgentTest.replay(AgentSnapshot.empty(),"2人去成都1天，预算0元",
                AiMessage.from("{\"type\":\"CREATE_TRIP\",\"changes\":{\"destination\":\"成都\",\"days\":1,\"qty\":2,\"budget\":0},\"evidence\":[{\"field\":\"DESTINATION\",\"effect\":\"ALLOW\",\"source\":\"2人去成都1天，预算0元\",\"value\":\"成都\"},{\"field\":\"DAYS\",\"effect\":\"ALLOW\",\"source\":\"2人去成都1天，预算0元\",\"value\":\"1\"},{\"field\":\"QTY\",\"effect\":\"ALLOW\",\"source\":\"2人去成都1天，预算0元\",\"value\":\"2\"},{\"field\":\"BUDGET\",\"effect\":\"ALLOW\",\"source\":\"2人去成都1天，预算0元\",\"value\":\"0\"}]}"),
                call("q","search_attractions","{}"),
                call("e","evaluate_itinerary","{\"schedule\":[{\"day\":1,\"attractions\":[\"成都老街\"]}]}"),
                AiMessage.from("费用999元"));
        assertEquals(0,result.getSnapshot().getState().getPlan().getTotalCny());
        assertFalse(result.getReply().contains("999"));
        assertTrue(result.getReply().contains("成都老街"));
    }

    @Test void replacingATicketDoesNotAuthorizeChangingHotelOrOtherDays() throws Exception {
        String text = "第二天换热门特展，没票就改看文化馆，其他不变。";
        AiMessage intent = AiMessage.from("{\"type\":\"OPTIMIZE_TRIP\",\"changes\":{\"ticket_name\":\"热门特展\"},"
                + "\"alternatives\":[\"TICKET\"],\"evidence\":["
                + "{\"field\":\"TICKET_NAME\",\"effect\":\"ALLOW\",\"value\":\"热门特展\",\"source\":\"第二天换热门特展\"},"
                + "{\"field\":\"CHANGE_TICKET\",\"effect\":\"ALLOW\",\"source\":\"没票就改看文化馆\"}]}");
        List<HangzhouRecording.Step> plan = HangzhouRecording.turns().get(13).getSteps();
        String replacement = plan.get(2).getCalls().get(0).getArguments();
        String permitted = replacement.replace("comfort","economy");
        AgentResult result = AgentTest.replay(TeachingScenario.planned(),text,intent,plan.get(1).answer(),
                call("room","evaluate_itinerary",replacement),
                call("day","evaluate_itinerary",permitted.replace("龙井村","河坊街")),
                call("allowed","evaluate_itinerary",permitted),plan.get(3).answer(),plan.get(4).answer());
        assertTrue(result.getSteps().stream().anyMatch(s -> s.getResult().contains("未授权变更酒店")), result.getReply());
        assertTrue(result.getSteps().stream().anyMatch(s -> s.getResult().contains("日程未授权修改")));
        AgentSnapshot.State state = result.getSnapshot().getState();
        assertEquals(HotelTier.ECONOMY,state.getPlan().getHotelTier());
        assertEquals("文化馆",state.getTrip().getTicketName());
        assertEquals(TeachingScenario.trip().getSchedule().get(2),state.getTrip().getSchedule().get(2));
    }

    @Test void modelCannotInventAnAttraction() throws Exception {
        List<AiMessage> actions = new ArrayList<>(steps().subList(0,2));
        String args = HangzhouRecording.turns().get(2).firstTrialArguments().replace("西湖","不存在的景点");
        actions.add(call("bad","evaluate_itinerary",args));
        actions.addAll(steps().subList(2,5));
        AgentResult result=run(actions);
        assertFalse(result.getReply().contains("不存在的景点"));
        assertTrue(result.getSteps().stream().anyMatch(s->s.getResult().contains("请选择已查询")));
    }
}
