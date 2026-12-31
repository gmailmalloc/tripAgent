package trip.application.graph;

import trip.application.agent.RunTimer;
import lombok.Value;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.action.InterruptionMetadata;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.bsc.langgraph4j.state.AgentState;

import java.util.Collection;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 流事件可能晚于下一节点启动。持久化成功后同步通知，确保审计或故障测试锁定真正的写入边界。
 */
@Value
class CheckpointBoundary implements BaseCheckpointSaver {
    /**
     * 绑定当前运行记录，所有节点写入都检查同一个取消标志。
     */
    private GraphRun run;

    /**
     * 启动本轮执行的线程。即使框架在其他线程保存节点，也要感知调用方中断。
     */
    private Thread owner;

    /**
     * 检查取消状态、写入节点和通知观察者共用同一临界区，防止取消后又写回旧草稿。
     */
    public RunnableConfig put(RunnableConfig config, Checkpoint checkpoint) throws Exception {
        synchronized (run.getStopped()) {
            if (run.getStopped().get() || owner.isInterrupted() || Thread.currentThread().isInterrupted())
                throw new InterruptedException();
            RunnableConfig next;
            try (RunTimer timer = new RunTimer(run.getId(), "checkpoint." + checkpoint.nodeId())) {
                next = run.getSaver().put(config, checkpoint);
            }
            run.getObserver().saved(checkpoint.nodeId(),new TravelState(checkpoint.state()));
            return next;
        }
    }

    public Collection<Checkpoint> list(RunnableConfig config) { return run.getSaver().list(config); }
    public Optional<Checkpoint> get(RunnableConfig config) { return run.getSaver().get(config); }
    public Tag release(RunnableConfig config) throws Exception { return run.getSaver().release(config); }
    public Tag release(RunnableConfig config,String message) throws Exception { return run.getSaver().release(config,message); }
    public Tag releaseOnError(RunnableConfig config,Throwable e) throws Exception { return run.getSaver().releaseOnError(config,e); }
    public Optional<Tag> tag(RunnableConfig config,Integer version) throws Exception { return run.getSaver().tag(config,version); }
    public <S extends AgentState> CompletableFuture<InterruptionMetadata<S>> registerInterruption(
            RunnableConfig config,InterruptionMetadata<S> info) {
        return run.getSaver().registerInterruption(config,info);
    }
    public void putSubGraphSaver(RunnableConfig config,RunnableConfig child,BaseCheckpointSaver saver) {
        run.getSaver().putSubGraphSaver(config,child,saver);
    }
    public Collection<SubGraphSaver> listSubGraphSaver(RunnableConfig config) {
        return run.getSaver().listSubGraphSaver(config);
    }
}
