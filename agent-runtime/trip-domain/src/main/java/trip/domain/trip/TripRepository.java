package trip.domain.trip;

import lombok.Value;

/**
 * 仓储只写入完整行程聚合。业务版本跟随条件和日程，仓储版本还要保护试算、余票与推荐。
 */
public interface TripRepository {
    /**
     * 在同一次读取中获取聚合及其乐观锁版本。版本只参与持久化，不进入报价和模型上下文。
     */
    @Value
    class StoredTrip {
        private Trip trip;
        private long storageVersion;
    }

    StoredTrip load(String tripId);

    default Trip find(String tripId) {
        StoredTrip stored = load(tripId);
        return stored == null ? null : stored.getTrip();
    }

    /**
     * 新增传 -1，更新传读取时的仓储版本。写入时同步核对会话归属。
     */
    void save(String sessionId, Trip trip, long expectedVersion);

    void delete(String tripId, long expectedVersion);
}
