package trip.application.tool;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.tool.ToolCallGuard.Key;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map.Entry;
import java.util.Map;
import java.util.concurrent.*;

/**
 * 只读供应商查询共享限额。等待排队的时间也计入本轮预算。
 */
@Component
public class ReadBatch {
    /**
     * 只读工具专用线程池，模型调用占用其他线程。
     */
    @Resource(name = "agentToolExecutor")
    private ThreadPoolExecutor pool;

    /**
     * 先提交去重后的查询，再按同一截止时间收集结果。任一环节退出时取消尚未完成的任务。
     */
    <T> Map<Key,T> run(Map<Key,Callable<T>> tasks, long deadlineNanos) throws InterruptedException {
        Map<Key,Future<T>> pending = new LinkedHashMap<>();
        try {
            submit(tasks, pending, deadlineNanos);
            return collect(pending, deadlineNanos);
        } catch (TimeoutException ex) {
            throw new BizException(408, "本轮工具查询超时，未提交该批结果。", BizException.Kind.TURN_LIMIT);
        } catch (RejectedExecutionException ex) {
            throw new BizException(503, "查询服务繁忙，请稍后重试。", BizException.Kind.TRANSIENT);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException) throw (RuntimeException) ex.getCause();
            if (ex.getCause() instanceof Error) throw (Error) ex.getCause();
            throw new IllegalStateException(ex.getCause());
        } finally {
            cancelPending(pending);
        }
    }

    /**
     * 每次提交前检查中断和剩余时间，已经超时的批次不再追加任务。
     */
    private <T> void submit(Map<Key,Callable<T>> tasks, Map<Key,Future<T>> pending, long deadlineNanos)
            throws InterruptedException, TimeoutException {
        for (Entry<Key,Callable<T>> entry : tasks.entrySet()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (deadlineNanos - System.nanoTime() <= 0) throw new TimeoutException();
            pending.put(entry.getKey(), pool.submit(entry.getValue()));
        }
    }

    /**
     * 每次等待只使用整批剩余时间，全部完成后再做最后一次时限检查。
     */
    private <T> Map<Key,T> collect(Map<Key,Future<T>> pending, long deadlineNanos)
            throws InterruptedException, ExecutionException, TimeoutException {
        Map<Key,T> values = new HashMap<>();
        for (Entry<Key,Future<T>> entry : pending.entrySet()) {
            T value = entry.getValue().get(deadlineNanos - System.nanoTime(), TimeUnit.NANOSECONDS);
            values.put(entry.getKey(), value);
        }
        if (deadlineNanos - System.nanoTime() <= 0) throw new TimeoutException();
        return values;
    }

    /**
     * 请求中断未完成的任务，并清除线程池队列中已取消的任务。
     */
    private <T> void cancelPending(Map<Key,Future<T>> pending) {
        boolean cancelled = false;
        for (Future<T> task : pending.values()) cancelled |= task.cancel(true);
        if (cancelled) pool.purge();
    }
}
