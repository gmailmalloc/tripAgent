package trip.application.tool;

import lombok.Value;
import trip.application.agent.AgentContext;
import trip.application.tool.ToolBinding.NoArguments;
import trip.client.dto.ToolDependencies;
import trip.client.json.Json;
import trip.domain.planning.TravelPolicy;
import trip.domain.dining.DiningPreference;
import trip.domain.ticket.TicketAvailability;
import trip.domain.trip.Trip;
import java.util.*;

/**
 * 只缓存本轮的模拟查询。检查点保存工具名与原始回执，恢复时按绑定的 Java 类型读取。
 */
public final class ToolCallGuard {
    /**
     * 同一工具只有业务依赖相同才可复用。模型为调用分配的 ID 不参与去重。
     */
    @Value
    public static class Key {
        private String name;

        /**
         * 查询依赖的序列化值，例如门票产品、日期和人数。
         */
        private String dependencies;
        static Key of(String name, ToolDependencies value) { return new Key(name, Json.stringify(value)); }
    }

    /**
     * 按实际票务条件区分缓存，更换景点、日期或人数后需要重新查票。
     */
    static ToolDependencies tickets(NoArguments ignored, AgentContext state) {
        Trip t = state.getTrip();
        return new ToolDependencies.Tickets(t.getProduct(), t.getDate(), t.getQty());
    }
    static ToolDependencies hotels(NoArguments ignored, AgentContext state) {
        return new ToolDependencies.Hotels(state.getTrip().getDestination(), state.getTrip().getNights());
    }
    static ToolDependencies attractions(NoArguments ignored, AgentContext state) {
        return new ToolDependencies.Attractions(state.getTrip().getDestination());
    }

    /**
     * 同一城市的不同口味分别缓存，避免复用不符合当前偏好的推荐。
     */
    static ToolDependencies restaurants(NoArguments ignored, AgentContext state) {
        DiningPreference choice = state.diningPreference();
        String key = choice.getEffect() == DiningPreference.Effect.PREFER ? choice.getFlavor()
                : choice.getEffect().name() + ":" + choice.getFlavor();
        return new ToolDependencies.Restaurants(state.getTrip().getDestination(), key);
    }

    /**
     * 当前用户请求内可复用的只读结果，不跨轮缓存余票等信息。
     */
    private final Map<Key,ToolResult.Read<?>> reads = new LinkedHashMap<>();

    /**
     * 旧门票可能已经被替换。其售罄回执曾影响改选决定，变化后不能只刷新最后一张票。
     */
    public boolean previousTicketChanged(TravelPolicy policy, TicketAvailability current) {
        for (ToolResult.Read<?> read : reads.values()) {
            if (!(read instanceof ToolResult.Tickets)) continue;
            TicketAvailability saved = ((ToolResult.Tickets) read).getValue();
            if (!saved.equals(current) && !saved.equals(policy.check(saved.getQuery()))) return true;
        }
        return false;
    }

    /**
     * 只承认本轮按原产品、日期和人数查到的回执。会话上轮留下的余票不授予换票权限。
     */
    public TicketAvailability checkedTicket(Trip trip) {
        for (ToolResult.Read<?> read : reads.values()) {
            if (!(read instanceof ToolResult.Tickets)) continue;
            TicketAvailability ticket = ((ToolResult.Tickets) read).getValue();
            if (ticket.matches(trip)) return ticket;
        }
        return null;
    }

    public void discardTickets() {
        reads.values().removeIf(read -> read instanceof ToolResult.Tickets);
    }

    ToolResult.Read<?> lookup(Key key) { return key == null ? null : reads.get(key); }

    /**
     * 按工具绑定核对只读标记及返回值类型，再放入本轮缓存。
     */
    void remember(Key key, ToolResult.Read<?> result) {
        ToolBinding<?,?> binding = ToolBinding.find(key.getName());
        if (binding == null || !binding.getStep().batch() || !binding.getOutputType().isInstance(result.getValue()))
            throw new IllegalArgumentException("缓存键与工具结果类型不一致");
        reads.put(key, result);
    }

    @Value
    public static class Read { private Key key; private String payload; }

    @Value
    public static class Image { private List<Read> reads; }

    /**
     * 保留依赖键和原始回执，恢复后仍能识别同一次查询。
     */
    public Image getImage() {
        return new Image(reads.entrySet().stream().map(e -> new Read(e.getKey(), e.getValue().observation())).toList());
    }

    /**
     * 逐条按工具绑定还原业务类型，整份快照解析成功后才合并到缓存。
     */
    public void restore(Image image) {
        Map<Key, ToolResult.Read<?>> restored = new LinkedHashMap<>();
        for (Read item : image.getReads()) {
            ToolBinding<?, ?> binding = ToolBinding.find(item.getKey().getName());
            if (binding == null) throw new IllegalStateException("无效的工具检查点");
            restored.put(item.getKey(), binding.restore(item));
        }
        reads.putAll(restored);
    }
}
