package trip.application.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.TimeUnit;

/**
 * 测量一次运行中的独立操作。票务网关耗时包含在工具批次内，二者不能相加。
 * 只输出运行编号的随机部分、操作名和耗时，计时信息不进入检查点。
 */
public final class RunTimer implements AutoCloseable {
    private static final Logger TIMING = LoggerFactory.getLogger("trip.timing");
    private final String turn;
    private final String operation;
    private final long start = System.nanoTime();

    public RunTimer(String runId, String operation) {
        this.turn = turnId(runId);
        this.operation = operation;
    }

    /**
     * 任务编号以会话、版本和随机编号组成。仅使用最后一段，避免同一会话的所有回合共用编号。
     */
    public static String turnId(String runId) {
        return runId.substring(runId.lastIndexOf(':') + 1);
    }

    @Override
    public void close() {
        TIMING.debug("runtime turn={} operation={} elapsedUs={}", turn, operation,
                TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start));
    }
}
