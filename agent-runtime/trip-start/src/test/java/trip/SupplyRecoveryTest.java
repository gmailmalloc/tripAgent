package trip;

import dev.langchain4j.data.message.AiMessage;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.application.agent.ContextBudgetManager;
import trip.application.executor.ChatCmdExe;
import trip.application.graph.GraphRun;
import trip.application.graph.TurnFrame;
import trip.client.json.Json;
import trip.client.dto.AgentEvent;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TravelPolicy;
import trip.domain.trip.TripChanges;
import trip.domain.trip.Trip;
import trip.infrastructure.checkpoint.SQLiteRunRegistry;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SupplyRecoveryTest {
    @TempDir
    Path directory;

    private TravelPolicy soldOut() {
        TravelPolicy original = OfflineBeans.policy();
        return new TravelPolicy(original.getHotels(), original.getTicketUnitCny(), original.getCapacity(),
                Collections.singletonMap("特展", 0), original.getQuoteSeconds(), original.getDiningOptions());
    }

    @Test
    void matchingTicketPriceDoesNotProveCurrentAvailability() {
        Trip before = TeachingScenario.planned().getState().restoreTrip();
        assertTrue(before.getTicket().isAvailable());
        assertThrows(BizException.class, () -> before.bookableSnapshot(soldOut()));
    }

    @Test
    void interruptAfterTicketQueryCannotReplayStaleAvailability() throws Exception {
        checkResume(false);
    }

    @Test
    void finishedButUncommittedReplyCannotExposeAnOldTicket() throws Exception {
        checkResume(true);
    }

    /**
     * 真实 SQLite 检查点分别停在首个工具批次和已完成待提交处。新进程的票价未变，库存已经归零。
     */
    private void checkResume(boolean finished) throws Exception {
        HangzhouRecording.Turn turn = HangzhouRecording.turns().get(2);
        SQLiteRunRegistry runs = OfflineBeans.runs(directory.resolve("runs.db"));
        GraphRun original = runs.begin("session", 2, turn.getText(), null);
        AtomicInteger count = new AtomicInteger();
        ChatCmdExe first = OfflineBeans.chat((req, emit) -> turn.getSteps().get(count.getAndIncrement()).answer(),
                OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults());
        if (finished) {
            first.handleRun(original, AgentSnapshot.empty(), turn.getText(), e -> {});
            runs.mark(original, "READY");
        } else {
            GraphRun interrupted = original.observing((node, state) -> {
                if ("tools".equals(node)) throw new IllegalStateException("模拟首批查询后中断");
            });
            assertThrows(Exception.class, () -> first.handleRun(interrupted, AgentSnapshot.empty(), turn.getText(), e -> {}));
            runs.mark(original, "FAILED");
        }
        GraphRun resumed = runs.begin("session", 2, turn.getText(), original.getId());
        assertTrue(resumed.isResume());
        assertEquals(finished ? 5 : 2, count.get());
        List<AgentEvent> output = new ArrayList<>();
        ChatCmdExe next = OfflineBeans.chatWithPolicy((req, emit) -> {
            int n = count.getAndIncrement();
            return n < turn.getSteps().size() ? turn.getSteps().get(n).answer() : AiMessage.from("结束");
        }, soldOut());
        try {
            if (finished) {
                BizException conflict = assertThrows(BizException.class,
                        () -> next.handleRun(resumed, AgentSnapshot.empty(), turn.getText(), output::add));
                assertEquals(409, conflict.getStatus());
                assertTrue(conflict.getMessage().contains("重新"), conflict.getMessage());
                assertEquals(5, count.get());
            } else {
                AgentResult result = next.handleRun(resumed, AgentSnapshot.empty(), turn.getText(), output::add);
                assertFalse(result.getSnapshot().getState().getTicket().isAvailable());
                assertTrue(result.getReply().contains("余票不足"));
                assertFalse(result.getReply().contains("可售，未锁票"));
                assertFalse(result.getSteps().stream().anyMatch(step -> "可售，未锁票".equals(step.getResult())));
            }
        } finally {
            runs.cancel(resumed);
        }
        assertFalse(output.stream().anyMatch(e -> e.getText() != null && e.getText().contains("可售，未锁票")));
    }

    @Test
    void oldCompletedBudgetAndQuoteStillNeedCurrentAuthorization() {
        AgentSnapshot before = TeachingScenario.planned();
        Trip original = before.getState().restoreTrip();
        Trip changed = original.adopt(original.update(new TripChanges(null, null, null, null, 5000, null, null)),
                OfflineBeans.policy());
        AgentSnapshot result = new AgentSnapshot(AgentSnapshot.State.from(changed, null, Collections.emptyList(), null), null);
        rejectsOldResult(before, "预算改为1000元", result);
        rejectsOldResult(before, "不要申请模拟报价", new AgentSnapshot(before.getState(), TeachingScenario.quote(before)));
    }

    @Test
    void oldUnconditionalWriteCannotBecomeAnAuthorizedFallback() {
        rejectPatch("没票就换文化馆", new TripChanges(null, null, null, null, null, "文化馆", null));
    }

    @Test
    void oldQuantityMustAlsoMatchTheOriginalSentence() {
        rejectPatch("改成三人", new TripChanges(null, null, null, 8, null, null, null));
    }

    private void rejectPatch(String text, TripChanges patch) {
        AgentSnapshot before = TeachingScenario.planned();
        Trip changed = before.getState().getTrip().update(patch);
        rejectsOldResult(before, text, new AgentSnapshot(AgentSnapshot.State.from(changed, null,
                Collections.emptyList(), null), null));
    }

    @Test
    void oldRecommendationMustNotReturnAnExcludedFlavor() {
        AgentSnapshot before = TeachingScenario.planned();
        Trip changed = before.getState().restoreTrip().recommend(Collections.singletonList(
                new Restaurant("旧候选", "招牌菜", "素食")));
        rejectsOldResult(before, "不要推荐素食餐厅", new AgentSnapshot(AgentSnapshot.State.from(changed, null,
                Collections.emptyList(), null), null));
    }

    /**
     * 按原有结构模拟旧版已完成校验但还未提交的结果，不能因为已有正文而跳过写入边界。
     */
    private void rejectsOldResult(AgentSnapshot before, String text, AgentSnapshot saved) {
        GraphRun local = GraphRun.transientRun();
        TurnFrame frame = new TurnFrame();
        frame.runId = local.getId();
        frame.sessionId = local.getSessionId();
        frame.version = local.getVersion();
        frame.model = OfflineBeans.settings().getOfflineModel();
        frame.text = text;
        frame.resources = OfflineBeans.context(before, event -> {}).getResources().getImage();
        frame.result = new AgentResult(saved, "旧答复", Collections.emptyList());
        Checkpoint checkpoint = new Checkpoint("old", Collections.<String, Object>singletonMap("frame", Json.stringify(frame)),
                "finish", "__END__");
        GraphRun resumed = new GraphRun(frame.sessionId, frame.version, frame.runId, checkpoint,
                local.getSaver(), local.getObserver());
        ChatCmdExe chat = OfflineBeans.chat((request, emit) -> fail("不应重放模型"),
                OfflineBeans.travel(query -> fail("不应查票")), ContextBudgetManager.defaults());
        BizException error = assertThrows(BizException.class, () -> chat.handleRun(resumed, before, text, event -> {}));
        assertEquals(409, error.getStatus());
        assertTrue(error.getMessage().contains("授权"), error.getMessage());
    }
}
