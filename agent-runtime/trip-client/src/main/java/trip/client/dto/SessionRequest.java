package trip.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Value;
import trip.BizException;

/**
 * 兼容旧网页携带的展示字段。确认预订时只使用报价编号和明确的用户决定。
 */
@Value
@JsonIgnoreProperties(ignoreUnknown = true)
public class SessionRequest {
    /**
     * 页面上一次读取的会话版本。使用包装类型以区分未传版本和初始版本 0。
     */
    private Long version;
    private String text;

    /**
     * 审批请求指向的报价编号，服务端会与当前待确认报价核对。
     */
    private String quoteId;

    /**
     * 明确区分确认、取消和未提供决定，缺失时不得默认取消。
     */
    private Boolean approved;

    /**
     * 继续或放弃某次执行时使用的任务编号，由服务端核对所属会话和版本。
     */
    private String runId;

    /**
     * 仅 true 订阅本轮教学事件，未传时沿用原有事件序列。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean observe;

    /**
     * 写操作前拒绝缺少版本号的请求，避免绕过并发校验。
     */
    public long requiredVersion() {
        if (version == null) throw new BizException("需要对话版本号。");
        return version;
    }
}
