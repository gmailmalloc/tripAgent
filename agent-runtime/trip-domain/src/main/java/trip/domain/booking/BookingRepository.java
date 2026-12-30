package trip.domain.booking;

/**
 * 仅以报价编号定位预订，版本比较与写入须原子执行。
 */
public interface BookingRepository {
    /**
     * 按报价编号加载预订，待审批时只有报价，处理后还包含用户决定对应的订单。
     */
    Booking find(String quoteId);

    /**
     * expectedVersion 为 -1 时仅新增；已有记录仅可从待确认状态推进一次。
     */
    void save(String sessionId, Booking booking, long expectedVersion);

    void delete(String quoteId, long expectedVersion);
}
