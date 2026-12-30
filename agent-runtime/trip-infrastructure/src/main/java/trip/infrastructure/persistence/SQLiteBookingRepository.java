package trip.infrastructure.persistence;

import trip.BizException;
import trip.application.service.AggregateChanges;
import trip.client.json.Json;
import trip.domain.booking.Booking;
import trip.domain.booking.BookingOrder;
import trip.domain.booking.BookingQuote;
import trip.domain.booking.BookingRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * 预订以报价编号为主键。更新时只写一次履约结果，不覆盖报价或延长有效期。
 */
final class SQLiteBookingRepository implements BookingRepository {
    /**
     * 与当前会话事务中的其他仓储共享连接。
     */
    private final Connection db;

    /**
     * 登记已完成审批的预订，供事务提交前检查关联会话版本。
     */
    private final AggregateChanges changes;

    SQLiteBookingRepository(Connection db, AggregateChanges changes) {
        this.changes = changes;
        this.db = db;
    }

    @Override
    public Booking find(String quoteId) {
        String sql = "SELECT version,quote_json,order_json FROM bookings WHERE quote_id=?";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setString(1, quoteId);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? restoreBooking(row, quoteId) : null;
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 从冻结的报价和可选订单恢复预订，核对报价编号与审批版本是否符合表中记录。
     */
    private Booking restoreBooking(ResultSet row, String quoteId) throws SQLException {
        String order = row.getString("order_json");
        String quote = row.getString("quote_json");
        BookingOrder result = order == null ? null : Json.read(order, BookingOrder.class);
        Booking restored = Booking.restore(Json.read(quote, BookingQuote.class), result);
        if (!quoteId.equals(restored.getQuoteId()) || row.getLong("version") != restored.getVersion())
            throw new BizException(409, "预订编号或版本与原始记录不匹配。");
        return restored;
    }

    /**
     * 新报价按唯一编号插入。已有预订只允许写入一次处理结果，成功后登记关联变更。
     */
    @Override
    public void save(String sessionId, Booking booking, long expectedVersion) {
        try {
            if (expectedVersion == -1) {
                insertQuote(sessionId, booking);
                return;
            }
            verifyPendingQuote(booking, expectedVersion);
            writeOrder(sessionId, booking);
            if (changes != null && expectedVersion >= 0) changes.bookingUpdated(sessionId, booking.getQuoteId());
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    private void insertQuote(String sessionId, Booking booking) throws SQLException {
        String insert = "INSERT INTO bookings(quote_id,session_id,version,quote_json,order_json) "
                + "VALUES(?,?,?,?,?) ON CONFLICT(quote_id) DO NOTHING";
        try (PreparedStatement write = db.prepareStatement(insert)) {
            write.setString(1, booking.getQuoteId());
            write.setString(2, sessionId);
            write.setLong(3, booking.getVersion());
            write.setString(4, Json.stringify(booking.getQuote()));
            write.setString(5, booking.getOrder() == null ? null : Json.stringify(booking.getOrder()));
            if (write.executeUpdate() != 1) throw stale();
        }
    }

    /**
     * 更新前要求从版本 0 推进到 1，且提交的报价快照必须与原记录完全相同。
     */
    private void verifyPendingQuote(Booking booking, long expectedVersion) {
        if (expectedVersion != 0 || booking.getVersion() != 1) throw stale();
        Booking current = find(booking.getQuoteId());
        if (current == null || current.getQuote() == null || !current.getQuote().equals(booking.getQuote())) throw stale();
    }

    /**
     * 将会话归属、待审批版本和订单为空一起放入更新条件，防止重复确认或取消。
     */
    private void writeOrder(String sessionId, Booking booking) throws SQLException {
        String sql = "UPDATE bookings SET version=1,order_json=? "
                + "WHERE quote_id=? AND session_id=? AND version=0 AND order_json IS NULL";
        try (PreparedStatement update = db.prepareStatement(sql)) {
            update.setString(1, Json.stringify(booking.getOrder()));
            update.setString(2, booking.getQuoteId());
            update.setString(3, sessionId);
            if (update.executeUpdate() != 1) throw stale();
        }
    }

    /**
     * 只删除版本符合预期且已不再被所属会话引用的报价。
     */
    @Override
    public void delete(String quoteId, long expectedVersion) {
        try {
            String sql = "DELETE FROM bookings WHERE quote_id=? AND version=? AND NOT EXISTS "
                    + "(SELECT 1 FROM sessions WHERE id=bookings.session_id AND json_extract(data,'$.quote_id')=bookings.quote_id)";
            try (PreparedStatement delete = db.prepareStatement(sql)) {
                delete.setString(1, quoteId);
                delete.setLong(2, expectedVersion);
                if (delete.executeUpdate() != 1) throw stale();
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    private static BizException stale() {
        return new BizException(409, "报价已变更或已处理，请刷新后再操作。");
    }
}
