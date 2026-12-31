package trip.application.intent;

import org.springframework.stereotype.Component;
import trip.BizException;
import trip.application.agent.AgentContext;
import trip.domain.memory.MemoryPatch;
import trip.domain.memory.MemorySnapshot;
import trip.domain.trip.Trip;
import trip.domain.trip.TripChanges;

import static trip.application.intent.IntentProposal.Type.*;

/**
 * 连接模型提案与执行路由。校验通过后返回候选行程和偏好，由后续节点决定何时应用。
 */
@Component
public class IntentValidator {
    /**
     * 先处理无法确定的意图，再检查修改范围，计算行程差异并核实授权，最后校验偏好变更。
     */
    public ValidatedIntent validate(IntentProposal request, AgentContext state, String text) {
        Trip base = state.getTrip();
        MemorySnapshot memory = state.getSummary().getMemory();
        if (request.getType() == null) throw new BizException("缺少意图类型。");
        if (request.getType() == UNKNOWN || request.getQuestion() != null)
            return new ValidatedIntent(request, base, memory, "请明确是规划、查票、推荐餐厅、查询还是申请模拟报价。");

        validateScope(request, base);
        validateDiningPreference(request, state);
        Trip candidate = base.update(request.getChanges());
        if (!ChangeAuthorization.check(base, candidate, state.getPolicy(), request, text)) {
            return new ValidatedIntent(null, candidate, memory, "未能核实人数、天数或游览日，请用明确的数字和单位确认。");
        }
        IntentProposal authorized = AdjustmentScope.normalizeTicket(request, base, text);
        if (authorized != request) {
            request = authorized;
            candidate = base.update(request.getChanges());
        }
        MemorySnapshot updated = applyPreferences(request, state, memory, text);
        if (requiresRecommendation(request)) {
            String selected = DiningSelection.resolve(text, state.getPolicy().getDiningOptions(),
                    updated, request.getDiningPreference()).getFlavor();
            if (request.getType() == RECOMMEND_FOOD && state.getSummary().declaresTasteChange(text, selected))
                throw new BizException("原文只陈述了已登记主体的新口味。请核对 UPDATE_PREFERENCE、原事实编号和版本。");
            request = request.withDiningPreference(selected);
        }
        return new ValidatedIntent(request, candidate, updated, null);
    }

    private boolean requiresRecommendation(IntentProposal request) {
        return request.getType() == RECOMMEND_FOOD || (canEditTrip(request.getType())
                && request.getQueries().contains(IntentProposal.Field.RESTAURANTS));
    }

    private boolean canEditTrip(IntentProposal.Type type) {
        return type == CREATE_TRIP || type == MODIFY_TRIP || type == OPTIMIZE_TRIP;
    }

    /**
     * 按意图限定写入范围，阻止查票、查询或报价请求附带行程变更。
     */
    private void validateScope(IntentProposal request, Trip base) {
        if (canEditTrip(request.getType())) return;
        if (request.getType() == RECOMMEND_FOOD) {
            validateRestaurantScope(request, base);
            return;
        }
        if (request.getChanges() != null || request.getHotelTier() != null || !request.getAlternatives().isEmpty())
            throw new BizException("本轮不能夹带行程修改。");
    }

    /**
     * 推荐饭店时只允许补齐缺失的目的地，已有城市和其他行程条件保持不变。
     */
    private void validateRestaurantScope(IntentProposal request, Trip base) {
        TripChanges changes = request.getChanges();
        TripChanges city = new TripChanges(changes == null ? null : changes.getDestination(),
                null, null, null, null, null, null);
        if (request.getHotelTier() != null || !request.getAlternatives().isEmpty()
                || changes != null && !city.equals(changes)
                || base.getDestination() != null && !base.update(city).equals(base))
            throw new BizException("推荐饭店只能补充目的地，不能修改已有行程。");
    }

    private void validateDiningPreference(IntentProposal request, AgentContext state) {
        String preference = request.getDiningPreference();
        if (preference != null && !state.getPolicy().getDiningOptions().contains(preference))
            throw new BizException("推荐偏好必须来自可用选项。");
    }

    /**
     * 用当前用户消息的编号和原文校验偏好操作，只读请求不能改写偏好。
     */
    private MemorySnapshot applyPreferences(IntentProposal request, AgentContext state, MemorySnapshot memory, String text) {
        IntentProposal.Type type = request.getType();
        if (request.getMemoryOperations().isEmpty()) {
            if (type == UPDATE_PREFERENCE) throw new BizException("请提供需要记录或撤销的偏好。");
            return memory;
        }
        if (!canEditTrip(type) && type != UPDATE_PREFERENCE && type != RECOMMEND_FOOD)
            throw new BizException("只读请求不能修改偏好。");
        return state.getSummary().proposePreferences(new MemoryPatch(request.getMemoryOperations()),
                text, state.getHistory().size() + 1);
    }
}
