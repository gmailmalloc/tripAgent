package trip.application.port;

import trip.domain.booking.BookingRepository;
import trip.domain.conversation.ChatSessionRepository;
import trip.domain.trip.TripRepository;

import java.sql.SQLException;

/**
 * 每轮读、写分别使用短事务。各仓储仅在回调内有效，不能跨模型调用保留。
 */
public interface AggregateUnitOfWork {
    /**
     * 在同一事务内访问会话、行程和预订三个仓储，保证读到或提交的是同一组聚合状态。
     */
    @FunctionalInterface
    interface Work<T> {
        T apply(ChatSessionRepository sessions, TripRepository trips, BookingRepository bookings) throws SQLException;
    }

    /**
     * 由基础设施开启事务，执行回调并负责提交或回滚。
     */
    <T> T transactional(Work<T> work) throws SQLException;
}
