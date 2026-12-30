package trip.client.api;

import lombok.Value;
import trip.client.dto.ChatSession;

import java.sql.SQLException;
import java.util.List;

/**
 * 会话生命周期与乐观版本提交。HTTP 写线程只在完整回合成功后提交。
 */
public interface SessionService {
    /**
     * 会话列表只展示标题、时间和版本，选中会话后再读取完整记录。
     */
    @Value
    public static class Summary {
        private String id;
        private String title;
        private double updatedAt;

        /**
         * 页面发起修改时携带此版本，服务端据此识别过时请求。
         */
        private long version;
    }
    static double now() { return System.currentTimeMillis() / 1000.0; }
    List<Summary> summaries() throws SQLException;
    ChatSession create() throws SQLException;
    ChatSession get(String id) throws SQLException;
    void delete(String id, long version) throws SQLException;

    /**
     * 基于本轮开始时的会话追加完整问答和业务结果，成功后返回持久化的新版本。
     */
    ChatSession save(ChatSession session, String input, double started, trip.client.dto.AgentResult result) throws SQLException;
}
