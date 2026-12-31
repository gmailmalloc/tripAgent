package trip.infrastructure.persistence;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Repository;
import org.sqlite.SQLiteConfig;
import trip.application.config.AgentSettings;
import trip.application.service.AggregateChanges;
import trip.application.service.SessionAssembly;
import trip.client.api.SessionService.Summary;
import trip.domain.planning.TravelPolicy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 让三个独立仓储共享一次短事务。模型推理和供应商调用在事务之外。
 */
@Repository("sessionGateway")
public class SessionStore extends SessionAssembly {
    /**
     * 存放已提交的会话、行程和预订，与未提交任务的检查点库分开。
     */
    @Resource(name = "sessionDatabase")
    private Path database;

    /**
     * 在写入行程和核对预订关联时重新验证试算的计价依据。
     */
    @Resource
    private TravelPolicy policy;

    /**
     * 提供数据库遇到锁冲突时的最长等待时间。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 标记本应用创建的数据库，防止将其他已有业务库当作当前结构直接使用。
     */
    private static final int APPLICATION_ID = 20261230;
    private String jdbcUrl;

    /**
     * 为每条连接统一启用外键、锁等待和事务模式。
     */
    private final SQLiteConfig options = new SQLiteConfig();

    /**
     * 快照查询延迟开启读事务，从连接层禁止写入，不预占 SQLite 写锁。
     */
    private final SQLiteConfig readOptions = new SQLiteConfig();

    /**
     * 启动时准备目录和连接参数，再在事务中确认数据库归属并建表。
     */
    @PostConstruct
    void initialize() throws IOException, SQLException {
        Path path = database.toAbsolutePath();
        prepareDirectory(path);
        jdbcUrl = "jdbc:sqlite:" + path;
        configureConnections();
        inTransaction(options, db -> {
            createSchema(db);
            return null;
        });
    }

    private void prepareDirectory(Path path) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(path.getParent(),
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(path.getParent());
        }
    }

    /**
     * 开启外键约束，设置锁等待时限，使用 IMMEDIATE 模式在事务开始时申请写入权限。
     */
    private void configureConnections() {
        options.enforceForeignKeys(true);
        options.setBusyTimeout(settings.getBusyMs());
        options.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        readOptions.setBusyTimeout(settings.getBusyMs());
        readOptions.setReadOnly(true);
        readOptions.setTransactionMode(SQLiteConfig.TransactionMode.DEFERRED);
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T apply(Connection db) throws SQLException;
    }

    /**
     * 一次回调使用一条连接，成功后统一提交。失败时先回滚，再将仓储包装的异常还原为 SQL 异常。
     */
    private <T> T inTransaction(SQLiteConfig config, SqlWork<T> work) throws SQLException {
        try (Connection db = DriverManager.getConnection(jdbcUrl, config.toProperties())) {
            db.setAutoCommit(false);
            try {
                T result = work.apply(db);
                db.commit();
                return result;
            } catch (SQLException | RuntimeException | Error ex) {
                rollback(db, ex);
                if (ex instanceof JdbcFailure) throw ((JdbcFailure) ex).getSql();
                throw ex;
            }
        }
    }

    /**
     * 回滚本身失败时，将异常附加到原始错误上，保留引发事务失败的原因。
     */
    private void rollback(Connection db, Throwable original) {
        try {
            db.rollback();
        } catch (SQLException failure) {
            original.addSuppressed(failure);
        }
    }

    @Override
    protected <T> T readSnapshot(Work<T> work) throws SQLException {
        return inTransaction(readOptions, db -> work.apply(new SQLiteChatSessionRepository(db),
                new SQLiteTripRepository(db, policy), new SQLiteBookingRepository(db)));
    }

    /**
     * 写操作共享一条连接。应用层显式协调关联校验和会话版本，JDBC 只负责事务与各仓储的 SQL。
     */
    @Override
    public <T> T transactional(Work<T> work) throws SQLException {
        return inTransaction(options, db -> AggregateChanges.execute(policy, work,
                new SQLiteChatSessionRepository(db), new SQLiteTripRepository(db, policy),
                new SQLiteBookingRepository(db)));
    }

    /**
     * 历史列表只读取会话头并按更新时间倒序返回，无需加载全部问答和行程。
     */
    @Override
    public List<Summary> summaries() throws SQLException {
        List<Summary> result = new ArrayList<>();
        String sql = "SELECT id,title,updated_at,version FROM sessions ORDER BY updated_at DESC";
        try (Connection db = DriverManager.getConnection(jdbcUrl, readOptions.toProperties());
             Statement query = db.createStatement(); ResultSet rows = query.executeQuery(sql)) {
            while (rows.next()) {
                result.add(new Summary(rows.getString("id"), rows.getString("title"),
                        rows.getDouble("updated_at"), rows.getLong("version")));
            }
        }
        return result;
    }

    /**
     * 先确认已有数据库可以使用，再写入应用标识并创建所需表。
     */
    private static void createSchema(Connection db) throws SQLException {
        try (Statement sql = db.createStatement()) {
            verifyDatabase(db, sql);
            sql.execute("PRAGMA application_id=" + APPLICATION_ID);
            createTables(sql);
        }
    }

    /**
     * 教学库只接收空库或同一应用的文件，校验必须在写入标识和建表之前完成。
     */
    private static void verifyDatabase(Connection db, Statement sql) throws SQLException {
        try (ResultSet tables = sql.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' LIMIT 1")) {
            if (!tables.next()) return;
            try (Statement probe = db.createStatement(); ResultSet marker = probe.executeQuery("PRAGMA application_id")) {
                if (!marker.next() || marker.getInt(1) != APPLICATION_ID)
                    throw new SQLException("请选择新的教学版数据库路径。原数据库未修改。");
            }
        }
    }

    /**
     * 三个聚合独立保存版本，行程和预订通过外键归属会话，删除会话时级联清理。
     */
    private static void createTables(Statement sql) throws SQLException {
        sql.execute("CREATE TABLE IF NOT EXISTS sessions ("
                + "id TEXT PRIMARY KEY, title TEXT NOT NULL, updated_at REAL NOT NULL, "
                + "version INTEGER NOT NULL, data TEXT NOT NULL)");
        sql.execute("CREATE TABLE IF NOT EXISTS trips ("
                + "trip_id TEXT PRIMARY KEY, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, "
                + "version INTEGER NOT NULL, data TEXT NOT NULL)");
        sql.execute("CREATE INDEX IF NOT EXISTS trips_session ON trips(session_id)");
        sql.execute("CREATE TABLE IF NOT EXISTS bookings ("
                + "quote_id TEXT PRIMARY KEY, session_id TEXT NOT NULL REFERENCES sessions(id) ON DELETE CASCADE, "
                + "version INTEGER NOT NULL, quote_json TEXT, order_json TEXT, "
                + "CHECK((version=0 AND quote_json IS NOT NULL AND order_json IS NULL) "
                + "OR (version=1 AND order_json IS NOT NULL)))");
        sql.execute("CREATE INDEX IF NOT EXISTS bookings_session ON bookings(session_id)");
    }
}
