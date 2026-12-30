package trip;

import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import trip.HangzhouRecording.Step;
import trip.HangzhouRecording.Turn;
import trip.application.agent.*;
import trip.application.executor.ChatCmdExe;
import trip.application.graph.GraphRun;
import trip.application.port.RunRegistry;
import trip.client.dto.*;
import trip.client.dto.AgentSnapshot.State;
import trip.domain.hotel.HotelTier;
import trip.domain.planning.*;
import trip.domain.trip.*;
import trip.infrastructure.checkpoint.SQLiteRunRegistry;

import java.nio.file.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static trip.client.json.Json.read;
import static trip.client.json.Json.stringify;

/**
 *  子 JVM 在 SQLite Saver 写成功之后直接退出，父进程只提供正式会话与尚未执行的模型响应。
 **/
@Timeout(45)
class GraphRecoveryTest {
    @TempDir Path dir;

    private static Turn turn(int n) throws Exception {
        return HangzhouRecording.turns().get(n - 1);
    }

    private static List<AiMessage> actions(int n) throws Exception {
        return turn(n).getSteps().stream().map(Step::answer).toList();
    }

    private static AgentSnapshot start(int n) throws Exception {
        if (n==3) return AgentSnapshot.empty();
        return TeachingScenario.planned();
    }

    private static AgentResult run(Path path, int n, String fault, int done) throws Exception {
        AgentSnapshot start=start(n);
        String text=turn(n).getText();
        SQLiteRunRegistry runs=OfflineBeans.runs(path.resolve("runs.db"));
        GraphRun run=runs.begin("hz",n-1,text,null);
        assertEquals(done>0,run.isResume());
        List<AiMessage> replies=actions(n);
        AtomicInteger counter=new AtomicInteger(done);
        ChatCmdExe cmd=OfflineBeans.chat((req,emit)->{
            int m=counter.incrementAndGet();
            if (n==3 && m==4) {
                String input = stringify(trip.application.model.ChatPayload.request("glm", req, OfflineBeans.settings()));
                assertTrue(input.contains("920") && input.contains("120"));
            }
            Files.writeString(path.resolve("calls.log"),m+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);
            return replies.get(m-1);
        },OfflineBeans.travel(OfflineBeans.policy()::check),ContextBudgetManager.defaults());
        AgentResult result=cmd.handleRun(run.observing((node,state)->{
            if ((node+":"+state.getFrame().decisions).equals(fault) && Boolean.getBoolean("trip.test.crashChild")) {
                Runtime.getRuntime().halt(86);
            }
        }),start,text,event->{});
        assertEquals(replies.size(),counter.get());
        runs.complete(run);
        assertNull(runs.find("hz",n-1));
        assertEquals(0,rows(path.resolve("runs.db")));
        return result;
    }

    private static int rows(Path db) {
        try (Connection c=DriverManager.getConnection("jdbc:sqlite:"+db);Statement s=c.createStatement();
             ResultSet rs=s.executeQuery("SELECT count(*) FROM LG4JCheckpoint")) {
            return rs.getInt(1);
        } catch (Exception e) {throw new AssertionError(e);}
    }

    public static void main(String[] args) throws Exception {
        if (!Boolean.getBoolean("trip.test.crashChild")) throw new IllegalStateException();
        run(Path.of(args[0]),Integer.parseInt(args[1]),args[2],0);
    }

    private AgentResult crashThenResume(int n,String node,int done) throws Exception {
        Path main=Path.of(System.getProperty("java.home"),"bin","java");
        Process p=new ProcessBuilder(main.toString(),"-Dtrip.test.crashChild=true","-Dfile.encoding=UTF-8",
                "-cp",System.getProperty("java.class.path"),GraphRecoveryTest.class.getName(),
                dir.toString(),String.valueOf(n),node).redirectErrorStream(true)
                .redirectOutput(dir.resolve("child.log").toFile()).start();
        try {
            assertTrue(p.waitFor(25,TimeUnit.SECONDS));
            assertEquals(86,p.exitValue(),()->{
                try {return Files.readString(dir.resolve("child.log"));} catch(Exception e) {return e.toString();}
            });
        } finally { if(p.isAlive()) p.destroyForcibly(); }
        assertEquals(done,Files.readAllLines(dir.resolve("calls.log")).size());
        assertTrue(rows(dir.resolve("runs.db"))>0);
        AgentResult result=run(dir,n,"",done);
        assertEquals(java.util.stream.IntStream.rangeClosed(1,actions(n).size()).mapToObj(String::valueOf).toList(),
                Files.readAllLines(dir.resolve("calls.log")));
        return result;
    }

    @Test void t3RestoresAfterFirstTrialWithoutRepeatingModelOrTools() throws Exception {
        AgentResult r=crashThenResume(3,"tools:2",3);
        assertEquals(640,r.getSnapshot().getState().getPlan().getTotalCny());
        assertEquals(HotelTier.ECONOMY,r.getSnapshot().getState().getPlan().getHotelTier());
        assertTrue(r.getSnapshot().getState().getTicket().isAvailable());
        assertEquals(2,r.getSteps().stream().filter(s->s.getLabel().startsWith("试算房票")).count());
    }

    @Test void t3RestoresPendingCallsBeforeTheToolsNode() throws Exception {
        AgentResult r=crashThenResume(3,"model:1",2);
        assertEquals(640,r.getSnapshot().getState().getPlan().getTotalCny());
        assertTrue(r.getSnapshot().getState().getTicket().isAvailable());
    }

    @Test void resumeAfterIntentContinuesWithTheNextPlanningDecision() throws Exception {
        State state = crashThenResume(5,"intent:0",1).getSnapshot().getState();
        assertEquals(2, state.getRestaurants().size());
        assertEquals(640, state.getPlan().getTotalCny());
    }

    @Test void readyResultCanBeCommittedWithoutAnyMoreCalls() throws Exception {
        assertTrue(crashThenResume(5,"finish:2",3).getReply().contains("龙井虾仁"));
    }

    @Test void rejectStaleOrSupersededRunAndForgetCancelledDraft() throws Exception {
        Path db=dir.resolve("runs.db");
        RunRegistry runs=OfflineBeans.runs(db);
        GraphRun first=runs.begin("s",2,"查票",null);
        runs.mark(first,"FAILED");
        assertThrows(BizException.class,()->runs.begin("s",2,"换酒店",first.getId()));
        assertThrows(BizException.class,()->runs.begin("other",2,"查票",first.getId()));
        assertThrows(BizException.class,()->runs.begin("s",3,"查票",first.getId()));
        GraphRun active=runs.begin("s",3,"下一轮",null);
        assertThrows(BizException.class,()->runs.begin("s",3,"下一轮",null));
        runs.cancel(active);
        assertNull(runs.find("s",3));
        assertThrows(BizException.class,()->runs.begin("s",3,"下一轮",active.getId()));
    }

    @Test void partialReadBatchCanRetryButNoCompletedModelDecisionIsRepeated() throws Exception {
        Path db=dir.resolve("partial.db");
        SQLiteRunRegistry registry=OfflineBeans.runs(db);
        String question=turn(3).getText();
        List<AiMessage> tape=actions(3);
        AtomicInteger calls=new AtomicInteger();
        AtomicInteger lookups=new AtomicInteger();
        ChatCmdExe planner=OfflineBeans.chat((r,e)->tape.get(calls.getAndIncrement()),
                OfflineBeans.travel(q->{
                    if (lookups.incrementAndGet()==1) throw new IllegalStateException("模拟批次内故障");
                    return OfflineBeans.policy().check(q);
                }),ContextBudgetManager.defaults());
        GraphRun first=registry.begin("test",2,question,null);
        assertThrows(Exception.class,()->planner.handleRun(first,AgentSnapshot.empty(),question,e->{}));
        assertEquals(2,calls.get());
        registry.mark(first,"FAILED");
        GraphRun second=registry.begin("test",2,question,first.getId());
        assertTrue(second.isResume());
        assertEquals("tools",second.getCheckpoint().nextNodeId());
        AgentResult result=planner.handleRun(second,AgentSnapshot.empty(),question,e->{});
        assertEquals(2,lookups.get());
        assertEquals(5,calls.get());
        assertEquals(640,result.getSnapshot().getState().getPlan().getTotalCny());
        registry.complete(second);
    }

    @Test void wrongTextAndVersionCannotConsumeSavedIntent() throws Exception {
        SQLiteRunRegistry registry=OfflineBeans.runs(dir.resolve("recovery.db"));
        AgentSnapshot before=start(5);
        String q=turn(5).getText();
        GraphRun first=registry.begin("web",16,q,null);
        List<AiMessage> replies=actions(5);
        AtomicInteger count=new AtomicInteger();
        ChatCmdExe planner=OfflineBeans.chat((req,events)->replies.get(count.getAndIncrement()),
                OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults());
        AgentResult completed=planner.handleRun(first,before,q,e->{});
        assertEquals(3,count.get());
        registry.mark(first,"READY");
        GraphRun next=registry.begin("web",16,q,first.getId());
        assertTrue(next.isResume());
        assertThrows(BizException.class,()->planner.handleRun(next,before,"另一条消息", e->{}));
        AgentResult same=planner.handleRun(next,before,q,e->{});
        assertEquals(completed.getReply(),same.getReply());
        assertEquals(3,count.get());
        registry.cancel(next);
        assertEquals(0,rows(dir.resolve("recovery.db")));
    }
}
