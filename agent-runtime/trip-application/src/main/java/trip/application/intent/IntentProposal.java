package trip.application.intent;

import lombok.Value;
import trip.domain.hotel.HotelTier;
import trip.domain.memory.MemoryOperation;
import trip.domain.trip.TripChanges;

import java.beans.ConstructorProperties;
import java.util.List;

/**
 * 模型只能提出意图和变更建议，不拥有路由及下单权限。
 */
@Value
public class IntentProposal {
    /**
     * 模型识别出的主要诉求，用于后续检查本轮允许修改的范围。
     */
    public enum Type { CREATE_TRIP, OPTIMIZE_TRIP, MODIFY_TRIP, RECOMMEND_FOOD,
        UPDATE_PREFERENCE, QUERY, PREVIEW_QUOTE, CHAT, UNKNOWN }

    /**
     * 用户希望答复中包含的内容，一次请求可以查询多项。
     */
    public enum Field { ITINERARY, HOTEL, TICKET, TOTAL, REMAINING, PREFERENCES, RESTAURANTS, ORDER }

    /**
     * 模型可尝试调整的行程要素，每种调整都需要独立授权。
     */
    public enum Adjust {
        HOTEL_TIER(ChangeAuthorization.Field.CHANGE_HOTEL),
        TICKET(ChangeAuthorization.Field.CHANGE_TICKET),
        SCHEDULE(ChangeAuthorization.Field.CHANGE_SCHEDULE);

        private final ChangeAuthorization.Field permission;
        Adjust(ChangeAuthorization.Field permission) { this.permission = permission; }
        public ChangeAuthorization.Field getPermission() { return permission; }
    }

    private Type type;

    /**
     * 建议对现有行程做的增量修改，实际差异由行程聚合应用后确定。
     */
    private TripChanges changes;

    /**
     * 用户指定的住宿档次，和允许模型另选住宿是两个独立条件。
     */
    private HotelTier hotelTier;

    /**
     * 模型提取出的备选授权，例如无票时能否更换景点。
     */
    private List<Adjust> alternatives;
    private List<Field> queries;

    /**
     * 建议新增、更新或撤销的偏好，交由领域服务校验来源。
     */
    private List<MemoryOperation> memoryOperations;

    /**
     * 非空时表示意图仍需澄清，校验阶段保留原行程和偏好。
     */
    private String question;

    /**
     * 各项变更和授权引用的本轮原文，供 {@link ChangeAuthorization} 核对。
     */
    private List<ChangeAuthorization.Evidence> evidence;

    /**
     * 本次饭店推荐使用的口味条件，是否长期记住取决于偏好操作。
     */
    private String diningPreference;

    @ConstructorProperties({"type","changes","hotelTier","alternatives","queries","memoryOperations","question","evidence","diningPreference"})
    public IntentProposal(Type type, TripChanges changes, HotelTier hotelTier, List<Adjust> alternatives,
                          List<Field> queries, List<MemoryOperation> memoryOperations, String question,
                          List<ChangeAuthorization.Evidence> evidence, String diningPreference) {
        this.evidence = copy(evidence);
        this.diningPreference = diningPreference;
        this.type = type;
        this.changes = changes;
        this.hotelTier = hotelTier;
        this.alternatives = copy(alternatives);
        this.queries = copy(queries);
        this.memoryOperations = copy(memoryOperations);
        this.question = question;
    }

    private static <T> List<T> copy(List<T> list) {
        if (list != null && list.stream().anyMatch(java.util.Objects::isNull)) throw new trip.BizException("数组元素不能为空。");
        return list == null ? List.of() : List.copyOf(list);
    }
}
