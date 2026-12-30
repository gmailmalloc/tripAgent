package trip.infrastructure.persistence;

import lombok.Value;
import trip.BizException;
import trip.application.service.AggregateChanges;
import trip.client.json.Json;
import trip.domain.dining.Restaurant;
import trip.domain.planning.TravelPolicy;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import trip.domain.trip.TripPlan;
import trip.domain.trip.TripRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * 同一日程版本可产生新试算或新余票，故单独维护仓储版本。
 */
final class SQLiteTripRepository implements TripRepository {
    /**
     * 绑定当前事务，行程和会话引用在同一事务内提交。
     */
    private final Connection db;

    /**
     * 核对方案试算结果时使用与规划阶段相同的计价规则。
     */
    private final TravelPolicy policy;

    /**
     * 记录行程内容是否影响已锁定的房票方案，供事务结束前检查。
     */
    private final AggregateChanges changes;

    SQLiteTripRepository(Connection db, AggregateChanges changes, TravelPolicy policy) {
        this.policy = policy;
        this.changes = changes;
        this.db = db;
    }

    /**
     * 行程表中的业务快照。仓储版本单独存于表列，行程业务版本保存在行程对象中。
     */
    @Value
    private static class Data {
        private Trip trip;
        private TripEvaluation plan;
        private TicketAvailability ticket;
        private List<Restaurant> restaurants;
    }

    @Override
    public TripPlan find(String tripId) {
        String sql = "SELECT session_id,version,data FROM trips WHERE trip_id=?";
        try (PreparedStatement query = db.prepareStatement(sql)) {
            query.setString(1, tripId);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? restorePlan(row, tripId) : null;
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 组合业务快照和仓储版本，并核对对象中的行程标识是否与查询键一致。
     */
    private TripPlan restorePlan(ResultSet row, String tripId) throws SQLException {
        Data data = Json.read(row.getString("data"), Data.class);
        TripPlan plan = new TripPlan(data.getTrip(), data.getPlan(), data.getTicket(),
                data.getRestaurants(), row.getLong("version"));
        if (!tripId.equals(plan.getTrip().getTripId())) throw new BizException(409, "行程编号与原始记录不匹配。");
        return plan;
    }

    /**
     * 先检查方案，再判断本次修改是否涉及行程、试算或票务。单独刷新饭店推荐也会推进仓储版本。
     */
    @Override
    public void save(String sessionId, TripPlan plan, long expectedVersion) {
        try {
            verifyPlan(plan, expectedVersion);
            boolean itineraryChanged = expectedVersion >= 0 && !plan.sameItinerary(find(plan.getTrip().getTripId()));
            writePlan(sessionId, plan, expectedVersion);
            if (expectedVersion >= 0) changes.tripUpdated(sessionId, plan.getTrip().getTripId(), itineraryChanged);
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    /**
     * 仓储版本用于避免并发覆盖，业务校验用于识别过期的试算或余票。
     */
    private void verifyPlan(TripPlan plan, long expectedVersion) {
        if (expectedVersion < -1 || expectedVersion >= 0 && plan.getStorageVersion() != expectedVersion) throw stale();
        plan.verifyVersion(policy);
    }

    /**
     * 新增行程从仓储版本 0 开始。更新同时匹配行程编号、所属会话和原版本。
     */
    private void writePlan(String sessionId, TripPlan plan, long expectedVersion) throws SQLException {
        String sql = expectedVersion == -1
                ? "INSERT INTO trips(data,trip_id,session_id,version) VALUES(?,?,?,0) ON CONFLICT(trip_id) DO NOTHING"
                : "UPDATE trips SET data=?,version=version+1 WHERE trip_id=? AND session_id=? AND version=?";
        try (PreparedStatement write = db.prepareStatement(sql)) {
            write.setString(1, Json.stringify(new Data(plan.getTrip(), plan.getPlan(), plan.getTicket(), plan.getRestaurants())));
            write.setString(2, plan.getTrip().getTripId());
            write.setString(3, sessionId);
            if (expectedVersion != -1) write.setLong(4, expectedVersion);
            if (write.executeUpdate() != 1) throw stale();
        }
    }

    /**
     * 只删除版本匹配且已不再被所属会话引用的行程。
     */
    @Override
    public void delete(String tripId, long expectedVersion) {
        try {
            String sql = "DELETE FROM trips WHERE trip_id=? AND version=? AND NOT EXISTS "
                    + "(SELECT 1 FROM sessions WHERE id=trips.session_id AND json_extract(data,'$.trip_id')=trips.trip_id)";
            try (PreparedStatement delete = db.prepareStatement(sql)) {
                delete.setString(1, tripId);
                delete.setLong(2, expectedVersion);
                if (delete.executeUpdate() != 1) throw stale();
            }
        } catch (SQLException failure) {
            throw new JdbcFailure(failure);
        }
    }

    private static BizException stale() {
        return new BizException(409, "行程已变更，请刷新后重试。");
    }
}
