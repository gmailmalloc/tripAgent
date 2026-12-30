package trip.application.graph;

import lombok.AllArgsConstructor;
import lombok.Value;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.bsc.langgraph4j.checkpoint.MemorySaver;
import trip.application.agent.ExecutionBudget;
import trip.client.json.JsonShape;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 每次用户输入独占一个线程标识。Observer 在框架成功写入节点之后通知，不参与序列化。
 */
@Value
@AllArgsConstructor
public class GraphRun implements JsonShape.FieldsOnly {
    private String sessionId;

    /**
     * 开始运行时的会话版本。会话已被其他请求修改时，旧草稿不能继续提交。
     */
    private long version;

    /**
     * 一次执行的唯一编号，同时用作 LangGraph4j 的 threadId。同一会话的不同消息各有自己的编号。
     */
    private String id;

    /**
     * 恢复入口携带的已保存节点状态。新任务从准备节点开始，此处为空。
     */
    private Checkpoint checkpoint;

    /**
     * 节点快照的读写入口。本地临时运行使用内存，网页运行使用持久化实现。
     */
    private BaseCheckpointSaver saver;
    private Observer observer;

    /**
     * 当前任务共享的取消标志，也是写检查点和保存失败用量时使用的锁。
     */
    private AtomicBoolean stopped;

    /**
     * 失败用量独立于节点快照保存，临时运行可以不提供该存储。
     */
    private UsageStore usage;

    /**
     * 失败节点的预算已消耗，但业务结果尚未形成检查点。
     */
    public interface UsageStore {
        ExecutionBudget.Image loadUsage(String runId);
        void saveUsage(String runId, ExecutionBudget.Image image);
    }

    public GraphRun(String sessionId, long version, String id, Checkpoint checkpoint,
                    BaseCheckpointSaver saver, Observer observer, AtomicBoolean stopped) {
        this(sessionId, version, id, checkpoint, saver, observer, stopped, null);
    }

    /**
     * 读取与当前恢复点匹配的用量，避免模型调用失败后再次获得完整额度。
     */
    public ExecutionBudget.Image getSavedUsage() {
        return usage == null ? null : usage.loadUsage(id);
    }

    /**
     * 在取消锁内写入尚未进入节点快照的用量，已停止的任务跳过写入。
     */
    public void saveUsage(ExecutionBudget.Image image) {
        if (usage == null) return;
        synchronized (stopped) {
            if (!stopped.get()) usage.saveUsage(id, image);
        }
    }

    public GraphRun(String sessionId, long version, String id, Checkpoint checkpoint,
                    BaseCheckpointSaver saver, Observer observer) {
        this(sessionId,version,id,checkpoint,saver,observer,new AtomicBoolean());
    }

    public boolean isResume() { return checkpoint!=null; }

    /**
     * 阻止后续检查点和失败用量写入。已有记录由运行注册表负责清理。
     */
    public void stop() {
        synchronized (stopped) { stopped.set(true); }
    }

    /**
     * 检查点成功保存后的回调，可用于观察实际完成的节点。
     */
    @FunctionalInterface
    public interface Observer {
        void saved(String node, TravelState state);
    }

    public RunnableConfig getConfig() {
        return RunnableConfig.builder().threadId(id).build();
    }

    /**
     * 为直接调用对话服务的入口创建独立的内存执行记录，进程重启后无法续跑。
     */
    public static GraphRun transientRun() {
        return new GraphRun("local",0,UUID.randomUUID().toString(),null,new MemorySaver(),(n,s)->{});
    }

    /**
     * 更换节点观察回调，同时沿用原任务的检查点、取消标志和额度存储。
     */
    public GraphRun observing(Observer listener) {
        return new GraphRun(sessionId,version,id,checkpoint,saver,listener,stopped,usage);
    }
}
