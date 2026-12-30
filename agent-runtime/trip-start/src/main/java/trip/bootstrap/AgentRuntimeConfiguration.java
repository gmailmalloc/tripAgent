package trip.bootstrap;

import jakarta.annotation.Resource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import trip.application.config.AgentLoopProperties;
import trip.application.config.AgentPrompts;
import trip.application.config.AgentSettings;
import trip.client.config.RuntimeFiles;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模型请求直接交接，供应商查询有界排队。Web 请求线程池由 WebConfiguration 管理。
 */
@Configuration(proxyBeanMethods = false)
public class AgentRuntimeConfiguration {
    /**
     * 本次启动共享的执行参数，决定循环边界和工作线程数量。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 静态工厂可在配置类实例化前提供配置，避免循环依赖。
     */
    @Bean static AgentSettings agentSettings() { return AgentSettings.load(); }

    @Bean AgentLoopProperties loopProperties() { return settings.getLoop(); }

    /**
     * 分别加载意图提取、规划决策和记忆提取的系统指令，供三个模型调用入口使用。
     */
    @Bean AgentPrompts agentPrompts() {
        return new AgentPrompts(RuntimeFiles.read("prompts/intent.txt").strip(),
                RuntimeFiles.read("prompts/planning.txt").strip(),
                RuntimeFiles.read("prompts/memory.txt").strip());
    }

    /**
     * 模型任务直接交给空闲或新建的线程。达到并发上限且无人接手时，由调用方处理调度失败。
     */
    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor agentModelExecutor() {
        return new ThreadPoolExecutor(0, settings.getModelWorkers(), settings.getIdleSeconds(), TimeUnit.SECONDS,
                new SynchronousQueue<>(), task -> daemon(task, "trip-model"));
    }

    /**
     * 并行查询使用独立的有界队列，限制供应商请求的并发量和排队数量。
     */
    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor agentToolExecutor() {
        AtomicInteger ids = new AtomicInteger();
        int workers = settings.getToolWorkers();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(workers, workers, settings.getIdleSeconds(), TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(settings.getToolQueue()),
                task -> daemon(task, "trip-tool-read-" + ids.incrementAndGet()));
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }
}
