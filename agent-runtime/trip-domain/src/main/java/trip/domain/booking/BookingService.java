package trip.domain.booking;

import trip.BizException;
import trip.domain.planning.contract.BookableTripSnapshot;

import java.time.Instant;
import java.util.UUID;

/**
 * 预订只依赖规划发布的可预订快照。报价与复核共用同一字段映射，预订上下文不读取行程内部模型。
 */
public final class BookingService {
    private BookingService() {}

    /**
     * 只有发起新报价才分配编号和有效期，重试确认时不能延长有效期。
     */
    static BookingQuote freeze(BookableTripSnapshot offer, int quoteSeconds) {
        if (quoteSeconds <= 0) throw new BizException("报价有效期无效。");
        return quote(offer, UUID.randomUUID().toString(), Instant.now().getEpochSecond() + quoteSeconds);
    }

    /**
     * 比对全部成交条件。即使行程版本相同，酒店档次和金额也可能已经改变。
     */
    static void verify(BookingQuote original, BookableTripSnapshot current) {
        if (!original.equals(quote(current, original.getQuoteId(), original.getExpiresAt())))
            throw new BizException(409, "报价不属于当前方案，请重新报价。");
    }

    private static BookingQuote quote(BookableTripSnapshot offer, String id, long expiry) {
        if (offer == null || offer.getTripId() == null || offer.getCheckIn() == null
                || offer.getTotalCny() <= 0 || offer.getHotelCny() < 0 || offer.getTicketCny() < 0
                || (long) offer.getHotelCny() + offer.getTicketCny() != offer.getTotalCny())
            throw new BizException(409, "可预订方案不完整或金额不一致。");
        return new BookingQuote(id, expiry, offer.getTripId(), offer.getTripVersion(), offer.getDestination(),
                offer.getCheckIn(), offer.getNights(), offer.getTravelers(), offer.getHotel(),
                offer.getTicketProduct(), offer.getTicketDate(), offer.getHotelCny(),
                offer.getTicketCny(), offer.getTotalCny());
    }
}
