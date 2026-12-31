package trip.application.service;

import trip.application.agent.RunTimer;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import trip.BizException;
import trip.application.executor.TripChatExecutor;
import trip.application.graph.GraphRun;
import trip.application.graph.TeachingObserver;
import trip.client.dto.TeachingEvent;
import trip.application.port.RunRegistry.Recovery;
import trip.application.port.RunRegistry;
import trip.application.port.SessionGateway;
import trip.client.api.SessionService;
import trip.client.dto.AgentResult;
import trip.client.dto.AgentSnapshot;
import trip.client.dto.ChatSession;
import trip.domain.booking.BookingDecision;
import trip.domain.booking.BookingQuote;

import java.sql.SQLException;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 不跨模型调用持有数据库事务。保存完整回合时由网关按原会话版本做乐观并发检查。
 */
@Service("sessions")
public class TripSessionService implements SessionService {
    /**
     * 保存已经提交的会话、行程和预订，供下一条消息读取。
     */
    @Resource
    private SessionGateway store;

    /**
     * 负责计算本轮结果，计算期间不持有会话写事务。
     */
    @Resource
    private TripChatExecutor chatExecutor;

    /**
     * 跟踪运行状态和恢复点，区分执行中、等待提交和执行失败。
     */
    @Resource
    private RunRegistry runs;

    private static double now() { return System.currentTimeMillis() / 1000.0; }

    public SessionView createSession() throws SQLException { return SessionView.of(create()); }

    public SessionView session(String id) throws SQLException { return SessionView.of(get(id)); }

    /**
     * 仅向客户端返回当前会话版本可继续或放弃的非运行中任务。
     */
    public RunRegistry.Recovery recovery(String id) throws SQLException {
        ChatSession session=get(id);
        Recovery recovery=runs.find(id,session.getVersion());
        return recovery!=null && !"RUNNING".equals(recovery.getStatus()) ? recovery : null;
    }

    /**
     * 核对会话版本和任务编号，避免旧页面误删后来创建的任务。
     */
    public void discard(String id,long version,String runId) throws SQLException {
        current(id,version);
        Recovery pending=runs.find(id,version);
        if (pending==null || !pending.getRunId().equals(runId)) throw new BizException(409,"任务已变更。");
        runs.remove(id);
    }

    private ChatSession current(String id, long version) throws SQLException {
        ChatSession session = get(id);
        if (version != session.getVersion()) throw new BizException(409, "对话已变更，请刷新后重试。");
        return session;
    }

    /**
     * 用户通过报价面板确认或取消时走这里。
     * 先核对报价与当前版本，确认时额外检查有效期，再走独立审批入口。
     */
    public SessionView decide(String id, long version, String quoteId, Boolean approved) throws Exception {
        ChatSession session = current(id, version);
        AgentSnapshot snapshot = session.getSnapshot();
        BookingQuote pending = snapshot.getPending();
        validateDecision(pending, quoteId, approved);
        double started = now();
        if (approved && started >= pending.getExpiresAt())
            throw new BizException(409, "报价已过期，请取消后重新获取报价。");

        String text = approved ? "确认" : "取消";
        BookingDecision decision = new BookingDecision(pending.getQuoteId(), approved);
        AgentResult result = chatExecutor.handle(snapshot, text, decision, event -> {});
        return SessionView.of(save(session, text, started, result));
    }

    private void validateDecision(BookingQuote pending, String quoteId, Boolean approved) {
        if (approved == null) throw new BizException("请明确确认或取消报价。");
        if (pending == null || pending.getQuoteId() == null || !pending.getQuoteId().equals(quoteId))
            throw new BizException(409, "报价已变更，请刷新后再操作。");
    }

    /**
     * 先校验会话，失败时 HTTP 入口仍能返回相应状态码，尚未开始推送事件。
     */
    public MessageTurn prepareMessage(String id, long version, String input) throws SQLException {
        return prepareMessage(id,version,input,null);
    }

    /**
     * 网页普通消息的入口。先检查会话版本与待确认报价，再登记本轮任务。
     * 返回的 {@link MessageTurn} 将计算与提交分开，允许连接中断时放弃结果。
     */
    public MessageTurn prepareMessage(String id, long version, String input, String resumeId) throws SQLException {
        ChatSession session = current(id, version);
        if (session.getSnapshot().getPending() != null) throw new BizException(409, "请先确认或取消当前报价。");
        if (input == null || input.isBlank()) throw new BizException("请填写消息内容。");
        String text=input.strip();
        return new MessageTurn(session,text,runs.begin(id,version,text,resumeId));
    }

    /**
     * 单条消息的工作副本。工作线程只负责计算，调用方确认连接有效后再提交。
     */
    public final class MessageTurn {
        /**
         * 本轮开始时读到的会话快照，提交前还要核对它的版本。
         */
        private final ChatSession session;
        private final String text;
        private final double started = now();

        /**
         * 绑定本条输入和会话版本，恢复时沿用原运行编号。
         */
        private final GraphRun run;

        /**
         * 由断连处理线程设置，计算线程在执行前后都检查此标志。
         */
        private volatile boolean cancelled;

        private MessageTurn(ChatSession session, String text, GraphRun run) {
            this.run=run;
            this.session = session;
            this.text = text;
        }

        /**
         * 运行执行图并转发进度。READY 表示已算出结果，此时本轮问答尚未写入会话。
         * 调用方收到 {@link PendingCommit} 后，在连接仍有效时提交。
         */
        public PendingCommit execute(BiConsumer<String, String> emit) throws Exception {
            return execute(emit, null);
        }

        /**
         * 可选的教学订阅只对当前请求生效。会话仍在 HTTP 线程发送完事件后提交。
         */
        public PendingCommit execute(BiConsumer<String, String> emit, Consumer<TeachingEvent> observer) throws Exception {
            try {
                current(session.getId(), session.getVersion());
                checkCancellation();
                GraphRun observed = TeachingObserver.attach(run, observer);
                AgentResult result = chatExecutor.handleRun(observed, session.getSnapshot(), text,
                        event -> emit.accept(event.getType().getCode(), event.getText()));
                checkCancellation();
                runs.mark(run, "READY");
                return () -> commit(result);
            } catch (InterruptedException interrupted) {
                cancel();
                throw interrupted;
            } catch (Exception failure) {
                if (shouldDiscard(failure)) runs.cancel(run);
                else runs.mark(run, "FAILED");
                throw failure;
            } finally {
                if (cancelled) runs.cancel(run);
            }
        }

        private void checkCancellation() throws InterruptedException {
            if (cancelled) throw new InterruptedException();
        }

        /**
         * 参数、配置和协议等错误无法靠原样续跑解决。可恢复的失败保留检查点。
         */
        private boolean shouldDiscard(Exception failure) {
            if (!(failure instanceof BizException)) return false;
            BizException error = (BizException) failure;
            return error.getStatus() < 500 || error.getKind() == BizException.Kind.CONFIGURATION
                    || error.getKind() == BizException.Kind.PROTOCOL || error.getKind() == BizException.Kind.INPUT_LIMIT
                    || error.getKind() == BizException.Kind.OUTPUT_LIMIT;
        }

        /**
         * 与取消操作互斥。成功写入会话后清理运行记录，版本冲突时撤销失效任务。
         */
        private synchronized SessionView commit(AgentResult result) throws SQLException {
            requireReadyToCommit();
            try (RunTimer timer = new RunTimer(run.getId(), "commit")) {
                ChatSession saved = save(session, text, started, result);
                runs.complete(run);
                return SessionView.of(saved);
            } catch (BizException stale) {
                runs.cancel(run);
                throw stale;
            }
        }

        /**
         * 只有会话版本未变化、运行编号相同且状态为 READY 的任务才能提交。
         */
        private void requireReadyToCommit() throws SQLException {
            if (cancelled) throw new BizException(409, "任务已取消。");
            if (get(session.getId()).getVersion() != session.getVersion()) {
                cancel();
                throw new BizException(409, "对话已变更，请刷新后再试。");
            }
            Recovery latest = runs.find(session.getId(), session.getVersion());
            if (latest == null || !run.getId().equals(latest.getRunId()) || !"READY".equals(latest.getStatus()))
                throw new BizException(409, "任务已失效。");
        }

        /**
         * 先阻止继续写入检查点，再清理运行记录，避免迟到的节点重新保存草稿。
         */
        public synchronized void cancel() {
            cancelled=true;
            run.stop();
            runs.cancel(run);
        }
    }

    /**
     * HTTP 线程在发送完前面的流式事件后调用，由此完成会话写入并取得最终视图。
     */
    @FunctionalInterface
    public interface PendingCommit {
        SessionView commit() throws SQLException;
    }

    @Override public List<Summary> summaries() throws SQLException { return store.summaries(); }
    @Override public ChatSession create() throws SQLException { return store.create(); }
    @Override public ChatSession get(String id) throws SQLException { return store.get(id); }
    @Override public void delete(String id, long version) throws SQLException { store.delete(id,version); runs.remove(id); }

    /**
     * 将本轮输入和答复成对追加，交给会话仓储做乐观版本检查和联合提交。
     */
    @Override public ChatSession save(ChatSession session, String input, double started, AgentResult result)
            throws SQLException {
        ChatSession updated = session.next(input, started, now(), result);
        return store.commit(updated);
    }
}
