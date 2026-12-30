package trip.domain.trip;

/**
 * 行程的业务版本只在旅行条件或日程变化时递增，仓储版本同时保护票务和试算。
 */
public interface TripRepository {
    /**
     * 按行程标识加载旅行条件、试算、余票和推荐，以及下次写入所需的仓储版本。
     */
    TripPlan find(String tripId);

    /**
     * 新增传 -1，已有行程传最后一次读取的仓储版本。
     */
    void save(String sessionId, TripPlan plan, long expectedVersion);

    void delete(String tripId, long expectedVersion);
}
