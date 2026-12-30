package trip.infrastructure.persistence;

import trip.BizException;
import trip.application.service.AggregateChanges;
import trip.client.json.Json;
import trip.domain.conversation.ChatSession;
import trip.domain.conversation.ChatSessionRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 会话负责消息、偏好与关联标识，版本以 SQL 条件更新为准。
 */
final class SQLiteChatSessionRepository implements ChatSessionRepository {
    /**
     * 当前事务的共享连接，保证归属核对能读到同一事务中的关联写入。
     */
    private final Connection db;

    /**
     * 记录写入前的会话，供事务结束时核对行程与预订引用的变化。
     */
    private final AggregateChanges changes;

    SQLiteChatSessionRepository(Connection db, AggregateChanges changes) {
        this.db = db;
        this.changes = changes;
    }

    /**
     * 先恢复对话内容及版本，再检查关联行程和报价是否都属于本会话。
     */
    @Override
    public ChatSession find(String id) {
        String sql = "SELECT title, updated_at, version, data FROM sessions WHERE id=?";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setString(1, id);
            try (ResultSet row = query.executeQuery()) {
                if (!row.next()) return null;
                ChatSession session = restoreSession(row, id);
                validateOwner(session);
                return session;
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 从 JSON 恢复消息、偏好和引用，以表中的标题、版本、更新时间为准。
     */
    private ChatSession restoreSession(ResultSet row, String id) throws SQLException {
        return Json.read(row.getString("data"), ChatSession.class)
                .withHeader(id, row.getString("title"), row.getLong("version"), row.getDouble("updated_at"));
    }

    /**
     * 检查新旧版本连续，再按预期版本写入。写入成功后登记旧快照，供跨聚合校验使用。
     */
    @Override
    public void save(ChatSession session, long expectedVersion) {
        if (expectedVersion < -1 || session.getVersion() != expectedVersion + 1)
            throw new BizException(409, "会话版本不连续，请刷新后重试。");
        boolean insert = expectedVersion == -1;
        ChatSession before = insert ? null : find(session.getId());
        String sql = saveStatement(insert);
        try (PreparedStatement write = db.prepareStatement(sql)) {
            bindSession(write, session, insert ? session.getVersion() : expectedVersion);
            if (write.executeUpdate() != 1) throw new BizException(409, "对话已变更，请刷新后重试。");
            if (changes != null) changes.sessionSaved(session.getId(), before);
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 新建时防止覆盖同名记录，更新时只有原版本匹配才在数据库内递增版本。
     */
    private String saveStatement(boolean insert) {
        return insert
                ? "INSERT INTO sessions(title,updated_at,data,id,version) VALUES(?,?,?,?,?) "
                        + "ON CONFLICT(id) DO NOTHING"
                : "UPDATE sessions SET title=?,updated_at=?,data=?,version=version+1 "
                        + "WHERE id=? AND version=?";
    }

    private void bindSession(PreparedStatement write, ChatSession session, long version) throws SQLException {
        write.setString(1, session.getTitle());
        write.setDouble(2, session.getUpdatedAt());
        write.setString(3, Json.stringify(session));
        write.setString(4, session.getId());
        write.setLong(5, version);
    }

    /**
     * 按会话编号和版本删除，版本不匹配时拒绝旧页面发起的删除。
     */
    @Override
    public void delete(String id, long expectedVersion) {
        try {
            try (PreparedStatement delete = db.prepareStatement("DELETE FROM sessions WHERE id=? AND version=?")) {
                delete.setString(1, id);
                delete.setLong(2, expectedVersion);
                if (delete.executeUpdate() != 1) throw new BizException(409, "会话已更新或不存在，请重新核对后再删除。");
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 校验非空引用指向的记录既存在又归属当前会话，防止拼接不同会话的业务数据。
     */
    private void validateOwner(ChatSession session) throws SQLException {
        if (session.getTripId() == null && session.getQuoteId() == null) return;
        String sql = "SELECT (? IS NULL OR EXISTS(SELECT 1 FROM trips WHERE trip_id=? AND session_id=?)) "
                + "AND (? IS NULL OR EXISTS(SELECT 1 FROM bookings WHERE quote_id=? AND session_id=?))";
        try (PreparedStatement check = db.prepareStatement(sql)) {
            bindOwner(check, 1, session.getTripId(), session.getId());
            bindOwner(check, 4, session.getQuoteId(), session.getId());
            try (ResultSet row = check.executeQuery()) {
                if (!row.next() || !row.getBoolean(1))
                    throw new BizException(409, "行程或预订不属于当前会话。");
            }
        }
    }

    private void bindOwner(PreparedStatement check, int first, String reference, String sessionId) throws SQLException {
        check.setString(first, reference);
        check.setString(first + 1, reference);
        check.setString(first + 2, sessionId);
    }
}
