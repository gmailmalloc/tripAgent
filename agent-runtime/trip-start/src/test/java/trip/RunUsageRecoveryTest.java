package trip;

import dev.langchain4j.data.message.AiMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import trip.application.agent.ContextBudgetManager;
import trip.application.agent.ExecutionBudget.Image;
import trip.application.agent.RunLimits;
import trip.application.executor.ChatCmdExe;
import trip.application.graph.GraphRun;
import trip.client.dto.AgentSnapshot;
import trip.infrastructure.checkpoint.SQLiteRunRegistry;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RunUsageRecoveryTest {
    @TempDir Path directory;

    private Path db() { return directory.resolve("work.db"); }

    private int usageRows() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + db());
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM trip_run_usage")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    @Test void continuingAfterRateLimitConsumesTheSameRequestAllowance() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        RunLimits limits = new RunLimits(Duration.ofSeconds(30), 120_000, 2, Map.of());
        ChatCmdExe cmd = OfflineBeans.chat((request, events) -> {
            calls.incrementAndGet();
            throw new BizException(502, "模拟上游限流", BizException.Kind.RATE_LIMIT);
        }, OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults(), limits);

        String id = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            SQLiteRunRegistry registry = OfflineBeans.runs(db());
            GraphRun run = registry.begin("test", 0, "你好", id);
            if (attempt > 1) {
                assertTrue(run.isResume());
                assertEquals(attempt - 1, run.getSavedUsage().getRequests());
                assertTrue(run.getSavedUsage().getInputTokens() > 0);
            }
            id = run.getId();
            BizException failure = assertThrows(BizException.class,
                    () -> cmd.handleRun(run, AgentSnapshot.empty(), "你好", e -> {}));
            if (attempt < 3) {
                assertEquals(BizException.Kind.RATE_LIMIT, failure.getKind());
                registry.mark(run, "FAILED");
                assertEquals(1, usageRows());
            } else {
                assertEquals(BizException.Kind.TURN_LIMIT, failure.getKind());
                registry.cancel(run);
            }
        }
        assertEquals(2, calls.get());
        assertEquals(0, usageRows());
    }

    @Test void newerCheckpointWinsOverOlderFailedAttempt() throws Exception {
        SQLiteRunRegistry registry = OfflineBeans.runs(db());
        GraphRun run = registry.begin("test", 0, "你好", null);
        Image image = new Image(12, 1, 17, 3, Map.of("search_hotels", 1), null);
        run.observing((node, state) -> {}).saveUsage(image);
        run.saveUsage(image);
        assertEquals(image, run.getSavedUsage());
        assertEquals(1, usageRows());
        registry.mark(run, "FAILED");

        GraphRun resumed = registry.begin("test", 0, "你好", run.getId());
        assertEquals(image, resumed.getSavedUsage());
        ChatCmdExe cmd = OfflineBeans.chat((request, events) -> AiMessage.from("{\"type\":\"CHAT\"}"),
                OfflineBeans.travel(OfflineBeans.policy()::check), ContextBudgetManager.defaults());
        AtomicInteger count = new AtomicInteger();
        cmd.handleRun(resumed.observing((node, state) -> {
            if ("finish".equals(node)) count.set(state.getFrame().resources.getRequests());
        }), AgentSnapshot.empty(), "你好", e -> {});
        assertEquals(2, count.get());
        assertNull(resumed.getSavedUsage());
        registry.complete(resumed);
        resumed.saveUsage(image);
        assertEquals(0, usageRows());
    }

    @Test void discardAndLateWritesLeaveNoBudgetForReplacementRun() throws Exception {
        SQLiteRunRegistry registry = OfflineBeans.runs(db());
        GraphRun run = registry.begin("test", 2, "原请求", null);
        Image usage = new Image(12, 5, 17, 3, Map.of(), null);
        run.saveUsage(usage);
        assertEquals(1, usageRows());
        registry.mark(run, "FAILED");
        GraphRun replacement = registry.begin("test", 2, "新请求", null);
        run.saveUsage(usage);
        assertNull(replacement.getSavedUsage());
        assertEquals(0, usageRows());
        replacement.saveUsage(usage);
        registry.cancel(replacement);
        replacement.saveUsage(usage);
        assertEquals(0, usageRows());
    }
}
