package trip.client.json;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.module.SimpleModule;
import trip.domain.booking.BookingDecision;
import trip.domain.hotel.HotelTier;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import trip.domain.trip.DayPlan;
import trip.client.api.ToolContract;

import java.time.LocalDate;
import java.util.List;

/**
 * 只处理协议和 JavaBean 的差异。Trip 的派生属性不进入存储。
 */
final class DomainJson {
    private DomainJson() {}

    /**
     * 集中注册领域模型的协议映射，让日程、报价审批、票务与会话类保持独立于序列化框架。
     */
    static SimpleModule module() {
        SimpleModule module = new SimpleModule("domain");
        module.setMixInAnnotation(DayPlan.class, ToolContract.Day.class);
        module.setMixInAnnotation(Trip.class, TripFields.class);
        module.setMixInAnnotation(HotelTier.class, Tier.class);
        module.setMixInAnnotation(BookingDecision.class, Decision.class);
        module.setMixInAnnotation(TicketAvailability.class, Ticket.class);
        ConversationJson.register(module);
        return module;
    }

    /**
     * 旧协议在 trip 内平铺出行条件，试算、余票和推荐仍由外层快照分别保存。
     * 仅列出协议允许的十个属性，避免将聚合内部对象或派生字段传给模型。
     */
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE,
            getterVisibility = JsonAutoDetect.Visibility.NONE, isGetterVisibility = JsonAutoDetect.Visibility.NONE)
    @JsonPropertyOrder({"trip_id", "version", "destination", "start_date", "days", "qty", "budget",
            "ticket_name", "ticket_day", "schedule"})
    private interface TripFields {
        @JsonProperty String getTripId();
        @JsonProperty int getVersion();
        @JsonProperty String getDestination();
        @JsonProperty LocalDate getStartDate();
        @JsonProperty Integer getDays();
        @JsonProperty Integer getQty();
        @JsonProperty Integer getBudget();
        @JsonProperty String getTicketName();
        @JsonProperty Integer getTicketDay();
        @JsonProperty List<DayPlan> getSchedule();
    }

    /**
     * 住宿档次对外使用业务定义的小写名称。
     */
    private interface Tier { @JsonValue String getValue(); }

    /**
     * 审批必须提供报价编号和明确的布尔决定，避免将缺失或空值解释为用户取消。
     */
    private interface Decision {
        @JsonProperty(required = true) String getQuoteId();
        @JsonProperty(required = true) @JsonSetter(nulls = Nulls.FAIL) boolean isApproved();
    }

    /**
     * 按实际票务字段保存回执，忽略派生查询对象，并要求显式提供可售状态、单价与预订标记。
     */
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY, getterVisibility = JsonAutoDetect.Visibility.NONE)
    private abstract static class Ticket {
        @JsonProperty(required = true) @JsonSetter(nulls = Nulls.FAIL) private boolean available;
        @JsonProperty(required = true) @JsonSetter(nulls = Nulls.FAIL) private int unitCny;
        @JsonProperty(required = true) @JsonSetter(nulls = Nulls.FAIL) private boolean reserved;
    }
}
