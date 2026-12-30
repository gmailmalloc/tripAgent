package trip.application.tool;

import lombok.Getter;
import trip.application.agent.AgentContext;
import trip.application.tool.TripTools.*;
import trip.client.dto.ExecutionStep;
import trip.client.json.Json;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;
import java.util.Objects;

/**
 * 业务值用于更新上下文，文字回执交给模型。只有 Read 可以并发和缓存。
 */
abstract class ToolResult<T> {
    /**
     * 保留带类型的业务结果，供合并状态、生成回执和描述执行步骤共用。
     */
    @Getter
    private final T value;
    ToolResult(T value) { this.value = Objects.requireNonNull(value); }

    /**
     * 返回模型可读取的完整业务结果，同时用于缓存快照和进展判断。
     */
    String observation() { return Json.stringify(value); }
    abstract String detail();

    /**
     * 把工具结果压缩为用户可读的执行步骤，详细回执仍保留给模型。
     */
    ExecutionStep describe(String label, String tool) {
        return new ExecutionStep(label, java.util.Collections.singletonList(tool), detail());
    }

    /**
     * 由调用线程按原请求顺序把结果写入本轮工作副本。
     */
    abstract void merge(AgentContext state);

    /**
     * 可独立执行的查询结果，允许并行获取并按依赖键复用。
     */
    abstract static class Read<T> extends ToolResult<T> {
        Read(T value) { super(value); }
    }

    static final class Tickets extends Read<TicketAvailability> {
        Tickets(TicketAvailability v) { super(v); }
        String detail() { return getValue().isAvailable() ? "可售，未锁票" : "余票不足"; }
        void merge(AgentContext state) { state.rememberTicket(getValue()); }
    }

    static final class Hotels extends Read<HotelOptions> {
        Hotels(HotelOptions v) { super(v); }
        String detail() { return getValue().getHotels().size() + " 档住宿套餐"; }
        void merge(AgentContext state) { state.getSearch().hotels(getValue().getHotels()); }
    }

    static final class Attractions extends Read<AttractionOptions> {
        Attractions(AttractionOptions v) { super(v); }
        String detail() { return getValue().getAttractions().size() + " 个候选景点"; }
        void merge(AgentContext state) { state.getSearch().attractions(getValue().getAttractions()); }
    }

    static final class Restaurants extends Read<RestaurantOptions> {
        Restaurants(RestaurantOptions v) { super(v); }
        String detail() { return getValue().getCandidates().size() + " 家当地特色饭店"; }
        void merge(AgentContext state) { state.recommend(getValue().getCandidates()); }
    }

    /**
     * 试算工具已更新当前方案，此处再将试算加入候选记录，供后续调整和最终选择。
     */
    static final class Evaluation extends ToolResult<TripEvaluation> {
        Evaluation(TripEvaluation v) { super(v); }
        String detail() {
            TripEvaluation plan = getValue();
            return plan.getTotalCny() + " 元，" + (plan.isFeasible() ? "可行" : "超支 " + plan.getExcessCny() + " 元");
        }
        void merge(AgentContext state) { state.getSearch().observeTrial(state.getTrip(), getValue()); }
    }
}
