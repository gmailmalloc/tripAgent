package trip.infrastructure.checkpoint;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.Checkpoint;
import org.bsc.langgraph4j.checkpoint.SQLiteSaverV2;
import org.springframework.stereotype.Repository;
import org.sqlite.SQLiteConfig;
import trip.BizException;
import trip.application.agent.ExecutionBudget;
import trip.application.config.AgentSettings;
import trip.application.graph.GraphRun;
import trip.application.graph.TravelState;
import trip.application.port.RunRegistry.Recovery;
import trip.application.port.RunRegistry;
import trip.client.json.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 活动检查点和业务库分开。只保存进行中的任务，完成提交或取消后清除草稿。
 * 使用 LangGraph4j 1.9 的 SQLite V2 表，事务内连同索引一起清理，避免 release 标签无限增长。
 */
@Repository("runRegistry")
public class SQLiteRunRegistry implements RunRegistry, GraphRun.UsageStore {
    /**
     * 独立的执行记录库，存放 LangGraph4j 检查点、任务索引和失败时的用量。
     */
    @Resource(name = "checkpointDatabase")
    private Path database;

    /**
     * 提供检查点保留时长、清理间隔和 SQLite 等待时限。
     */
    @Resource
    private AgentSettings settings;

    private String url;

    /**
     * 下次允许扫描过期任务的时间戳，单位为秒。由新请求触发检查。
     */
    private long nextSweep;

    /**
     * 由执行图写入节点快照，恢复时按运行编号和检查点编号读取。
     */
    private SQLiteSaverV2 saver;

    /**
     * 准备数据库和检查点存储，恢复遗留任务状态，再清理已过期的非运行任务。
     */
    @PostConstruct
    void initialize() throws Exception {
        Path path = database.toAbsolutePath();
        prepareDirectory(path);
        url = "jdbc:sqlite:" + path;
        saver = createSaver(path);
        initializeRunTables();
        sweep();
    }

    private void prepareDirectory(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix"))
            Files.createDirectories(path.getParent(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        else Files.createDirectories(path.getParent());
    }

    /**
     * 绑定执行图状态的编解码器，使框架读取的检查点可还原为应用层回合草稿。
     */
    private SQLiteSaverV2 createSaver(Path path) throws Exception {
        SQLiteConfig config = new SQLiteConfig();
        config.setBusyTimeout(settings.getBusyMs());
        return SQLiteSaverV2.builder().databasePath(path.toString()).config(config)
                .stateSerializer(new TravelState.Codec()).createTables(true).build();
    }

    /**
     * 每个会话只保留一条活动任务，失败用量额外关联到检查点。启动时将遗留的运行中任务标为中断。
     */
    private void initializeRunTables() throws SQLException {
        try (Connection db = open(); Statement sql = db.createStatement()) {
            sql.execute("CREATE TABLE IF NOT EXISTS trip_runs(\n" +
                    "    session_id TEXT PRIMARY KEY, base_version INTEGER NOT NULL,\n" +
                    "    run_id TEXT NOT NULL UNIQUE, input TEXT NOT NULL,\n" +
                    "    status TEXT NOT NULL, updated INTEGER NOT NULL)\n");
            sql.execute("CREATE TABLE IF NOT EXISTS trip_run_usage(\n" +
                    "    run_id TEXT PRIMARY KEY, checkpoint_id TEXT, usage_json TEXT NOT NULL)\n");
            sql.executeUpdate("UPDATE trip_runs SET status='INTERRUPTED' WHERE status='RUNNING'");
        }
    }

    private Connection open() throws SQLException { return DriverManager.getConnection(url); }
    private static long now() { return Instant.now().getEpochSecond(); }

    /**
     * 按最近更新时间清理超过保留期的非运行任务，记录下一次扫描时机。
     */
    private void sweep() throws SQLException {
        nextSweep = now() + settings.getCheckpointSweep();
        String sql = "SELECT run_id FROM trip_runs WHERE status<>'RUNNING' AND updated < ?";
        try (Connection db = open(); PreparedStatement query = db.prepareStatement(sql)) {
            query.setLong(1, now() - settings.getCheckpointTtl());
            for (String id : expiredRunIds(query)) purge(id);
        }
    }

    private List<String> expiredRunIds(PreparedStatement query) throws SQLException {
        try (ResultSet rows = query.executeQuery()) {
            List<String> ids = new ArrayList<>();
            while (rows.next()) ids.add(rows.getString(1));
            return ids;
        }
    }

    /**
     * 按会话查找任务。版本落后或任务过期时清理旧记录，返回给调用方的状态可能仍是运行中。
     */
    @Override
    public synchronized Recovery find(String sessionId, long version) throws SQLException {
        String id;
        try (Connection db = open(); PreparedStatement query = db.prepareStatement("SELECT * FROM trip_runs WHERE session_id=?")) {
            query.setString(1, sessionId);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) return null;
                id = row.getString("run_id");
                if (canResume(row, version)) return new Recovery(id, row.getString("input"), row.getString("status"));
            }
        }
        purge(id);
        return null;
    }

    /**
     * 只允许同一会话版本在有效期内续跑。请求版本落后时报告冲突，避免清掉较新的任务。
     */
    private boolean canResume(ResultSet row, long version) throws SQLException {
        long base = row.getLong("base_version");
        if (base > version) throw new BizException(409, "对话已变更，请刷新后再试。");
        return base == version && row.getLong("updated") >= now() - settings.getCheckpointTtl();
    }

    /**
     * SQLite 时间戳可能同毫秒。单一写入者按实际插入顺序选最后一条，再由 Saver 解码。
     */
    private static final String LATEST = "SELECT c.checkpoint_id FROM LG4JThread t JOIN LG4JCheckpoint c USING(thread_id)\n" +
            "WHERE t.thread_name=? ORDER BY c.rowid DESC LIMIT 1\n";

    /**
     * 定位最后写入的节点，再由框架恢复完整快照。尚未保存过节点时返回空值。
     */
    private Checkpoint latest(String id) throws SQLException {
        try (Connection db=open();PreparedStatement q=db.prepareStatement(LATEST)) {
            q.setString(1,id);
            try (ResultSet row=q.executeQuery()) {
                if (!row.next()) return null;
                RunnableConfig config=RunnableConfig.builder().threadId(id).checkPointId(row.getString(1)).build();
                return saver.get(config).orElseThrow(() -> new BizException(409,"检查点已失效，请放弃本轮后重新发送。"));
            }
        }
    }

    /**
     * 相同版本和原文可以复用已有任务，输入变化时清理旧草稿。指定恢复编号时还要检查编号是否匹配。
     * 续跑时由 {@link #latest} 取得最近一次节点快照，尚未写入该快照的失败用量另由 {@link #loadUsage} 读取。
     */
    @Override
    public synchronized GraphRun begin(String sessionId, long version, String text, String resumeId) throws SQLException {
        if (now() >= nextSweep) sweep();
        Recovery existing = find(sessionId, version);
        validateResume(existing, text, resumeId);

        boolean continuing = existing != null && existing.getText().equals(text);
        if (existing != null && !continuing) purge(existing.getRunId());
        String id = continuing ? existing.getRunId() : sessionId + ":" + version + ":" + UUID.randomUUID();
        Checkpoint checkpoint = continuing ? latest(id) : null;
        markRunning(sessionId, version, id, text);
        return new GraphRun(sessionId, version, id, checkpoint, saver, (node, state) -> {}, new AtomicBoolean(), this);
    }

    /**
     * 禁止重复执行运行中的任务，显式恢复还要求任务编号与原文同时匹配。
     */
    private void validateResume(Recovery existing, String text, String resumeId) {
        if (existing != null && "RUNNING".equals(existing.getStatus())) throw new BizException(409, "任务正在执行。");
        if (resumeId != null && (existing == null || !resumeId.equals(existing.getRunId()) || !text.equals(existing.getText())))
            throw new BizException(409, "任务与会话版本或输入不匹配。");
    }

    /**
     * 用带条件的插入或更新占用会话，只允许同一编号的非运行任务重新开始。
     */
    private void markRunning(String sessionId, long version, String id, String text) throws SQLException {
        String sql = "INSERT INTO trip_runs(session_id,base_version,run_id,input,status,updated)\n" +
                "VALUES(?,?,?,?,'RUNNING',?) ON CONFLICT(session_id) DO UPDATE\n" +
                "SET status='RUNNING',updated=excluded.updated WHERE run_id=excluded.run_id AND status<>'RUNNING'\n";
        try (Connection db = open(); PreparedStatement write = db.prepareStatement(sql)) {
            write.setString(1, sessionId);
            write.setLong(2, version);
            write.setString(3, id);
            write.setString(4, text);
            write.setLong(5, now());
            if (write.executeUpdate() != 1) throw new BizException(409, "已有任务，请刷新会话。");
        }
    }

    /**
     * 仅覆盖同一恢复点的计数。新节点提交后，它自己的快照已经包含此前的消耗。
     */
    @Override public synchronized ExecutionBudget.Image loadUsage(String runId) {
        String query = "SELECT usage_json FROM trip_run_usage WHERE run_id=? AND checkpoint_id IS (" + LATEST + ")";
        try (Connection db = open(); PreparedStatement statement = db.prepareStatement(query)) {
            statement.setString(1, runId);
            statement.setString(2, runId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Json.read(rows.getString(1), ExecutionBudget.Image.class) : null;
            }
        } catch (SQLException failure) {
            throw new BizException(500, "本轮执行额度暂时无法读取。");
        }
    }

    /**
     * 只更新仍在运行的任务，取消、删除、成功提交后的迟到写入不会重建记录。
     */
    @Override public synchronized void saveUsage(String runId, ExecutionBudget.Image image) {
        String query = "INSERT INTO trip_run_usage (run_id, checkpoint_id, usage_json)\n" +
                "SELECT run_id, (" + LATEST + "), ? FROM trip_runs WHERE run_id=? AND status='RUNNING'\n" +
                "ON CONFLICT(run_id) DO UPDATE SET checkpoint_id=excluded.checkpoint_id, usage_json=excluded.usage_json\n";
        try (Connection db = open(); PreparedStatement statement = db.prepareStatement(query)) {
            statement.setString(1, runId);
            statement.setString(2, Json.stringify(image));
            statement.setString(3, runId);
            statement.executeUpdate();
        } catch (SQLException failure) {
            throw new BizException(500, "本轮执行额度暂时无法保存。");
        }
    }

    /**
     * 按任务编号记录计算结果状态和更新时间，后续提交或恢复据此判断任务是否仍有效。
     */
    @Override public synchronized void mark(GraphRun run,String status) {
        try (Connection db=open();PreparedStatement q=db.prepareStatement("UPDATE trip_runs SET status=?,updated=? WHERE run_id=?")) {
            q.setString(1,status);
            q.setLong(2,now());
            q.setString(3,run.getId());
            q.executeUpdate();
        } catch(SQLException error) { throw new BizException(500,"执行状态暂时无法保存。"); }
    }

    /**
     * 通过会话编号定位并清理关联任务，用于放弃草稿或删除会话。
     */
    @Override public synchronized void remove(String sessionId) throws SQLException {
        try (Connection db=open();PreparedStatement q=db.prepareStatement("SELECT run_id FROM trip_runs WHERE session_id=?")) {
            q.setString(1,sessionId);
            try (ResultSet row=q.executeQuery()) {
                String id=row.next()?row.getString(1):null;
                row.close();
                if (id!=null) purge(id);
            }
        }
    }

    /**
     * 会话已提交，清理失败时保留告警，避免把已成功的业务提交误报为失败。
     */
    @Override public synchronized void complete(GraphRun run) {
        try { purge(run.getId()); }
        catch (SQLException error) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "已提交会话，检查点待下次清理。");
        }
    }

    /**
     * 取消尚未提交的任务时清理对应记录，清理失败需反馈给调用方。
     */
    @Override public synchronized void cancel(GraphRun run) {
        try { purge(run.getId()); }
        catch (SQLException error) { throw new BizException(500,"未能清理已取消的任务。"); }
    }

    /**
     * 在同一事务中清理图状态、失败用量和运行记录，任一步失败都回滚。
     */
    private void purge(String id) throws SQLException {
        try (Connection db = open()) {
            db.setAutoCommit(false);
            try {
                deleteRunData(db, id);
                db.commit();
            } catch (SQLException error) {
                db.rollback();
                throw error;
            }
        }
    }

    /**
     * 先利用线程和标签找到节点快照并删除，再移除索引与应用记录，避免遗留无法定位的快照。
     */
    private void deleteRunData(Connection db, String id) throws SQLException {
        String[] statements = {
                "DELETE FROM LG4JCheckpoint WHERE thread_id IN (SELECT thread_id FROM LG4JThread WHERE thread_name=?1 UNION SELECT thread_id FROM LG4JThreadTag WHERE thread_name=?1)",
                "DELETE FROM LG4JThreadTag WHERE thread_name=?",
                "DELETE FROM LG4JThread WHERE thread_name=?",
                "DELETE FROM trip_run_usage WHERE run_id=?",
                "DELETE FROM trip_runs WHERE run_id=?"
        };
        for (String sql : statements) {
            try (PreparedStatement delete = db.prepareStatement(sql)) {
                delete.setString(1, id);
                delete.executeUpdate();
            }
        }
    }
}
