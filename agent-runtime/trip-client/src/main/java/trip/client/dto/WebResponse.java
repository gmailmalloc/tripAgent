package trip.client.dto;

import lombok.Value;
import trip.client.api.SessionService.Summary;
import trip.client.json.JsonShape;
import trip.domain.shared.Immutable;

import java.beans.ConstructorProperties;
import java.util.List;

/**
 * 网页响应只包含对外协议中的字段。
 */
public final class WebResponse {
    private WebResponse() {}

    @Value
    public static class Health {
        private boolean ok;
    }

    /**
     * 页面初次加载或刷新列表时获取会话摘要和当前模型名称。
     */
    @Value
    public static class SessionList {
        private List<Summary> sessions;
        private String model;

        @ConstructorProperties({"sessions", "model"})
        public SessionList(List<Summary> sessions, String model) {
            this.sessions = Immutable.list(sessions);
            this.model = model;
        }
    }

    /**
     * 列出当前会话中断后可继续的任务，页面可据此恢复原始输入或放弃本次执行。
     */
    @Value
    public static class RecoveryStatus implements JsonShape.NonNull {
        private String runId;
        private String text;
        private String status;

        /**
         * 没有可恢复任务时，旧版网页约定收到空对象。
         */
        public static RecoveryStatus empty() {
            return new RecoveryStatus(null, null, null);
        }
    }

    /**
     * 流式响应开始之前返回给页面的错误对象，只包含可公开的提示。
     */
    @Value
    public static class Failure {
        private String error;
    }
}
