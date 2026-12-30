package trip.domain.booking;

import lombok.Value;
import trip.BizException;
import trip.domain.shared.Text;

import java.beans.ConstructorProperties;

/**
 * 来自用户的独立确认请求，不接收价格、库存或其他交易参数。
 */
@Value
public class BookingDecision {
    /**
     * 用户在报价面板选中的报价编号，防止旧页面的操作作用到新报价。
     */
    private String quoteId;

    /**
     * 用户是否明确同意这份报价，取消也要针对同一编号作出决定。
     */
    private boolean approved;

    @ConstructorProperties({"quoteId", "approved"})
    public BookingDecision(String quoteId, boolean approved) {
        if (Text.isBlank(quoteId)) {
            throw new BizException("请明确确认或取消指定的模拟报价。");
        }
        this.quoteId = quoteId;
        this.approved = approved;
    }
}
