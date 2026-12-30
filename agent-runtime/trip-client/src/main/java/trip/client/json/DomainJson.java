package trip.client.json;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonProperty;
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
        module.setMixInAnnotation(Trip.class, JsonShape.FieldsOnly.class);
        module.setMixInAnnotation(HotelTier.class, Tier.class);
        module.setMixInAnnotation(BookingDecision.class, Decision.class);
        module.setMixInAnnotation(TicketAvailability.class, Ticket.class);
        ConversationJson.register(module);
        return module;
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
