package trip.infrastructure.mcp;

import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;
import trip.application.config.AgentSettings;
import trip.domain.planning.TravelPolicy;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;

import java.util.function.Function;

/**
 * 只在主进程注入配置，每次查票仍使用独立的 MCP 会话。
 */
@Component("ticketLookup")
public class McpTicketLookup implements Function<TicketQuery, TicketAvailability> {
    /**
     * 传给票务子进程的模拟库存和价格规则，与主进程报价复核共用。
     */
    @Resource
    private TravelPolicy policy;

    /**
     * 限制本次协议交互和等待子进程退出的时间。
     */
    @Resource
    private AgentSettings settings;

    /**
     * 将工具层的查票条件转交给独立 MCP 客户端，返回已核对的余票回执。
     */
    @Override
    public TicketAvailability apply(TicketQuery query) {
        return TicketMcp.check(policy, query, settings);
    }
}
