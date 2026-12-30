package trip.application.port;

import trip.client.api.SessionService.Summary;
import trip.client.dto.ChatSession;

import java.sql.SQLException;
import java.util.List;

/**
 * 会话生命周期与乐观版本提交。HTTP 写线程只在完整回合成功后提交。
 */
public interface SessionGateway {
    List<Summary> summaries() throws SQLException;
    ChatSession create() throws SQLException;

    /**
     * 读取已提交的会话快照，作为下一轮工作副本的起点。
     */
    ChatSession get(String id) throws SQLException;

    /**
     * 按版本删除会话，防止旧页面删除已被更新的内容。
     */
    void delete(String id, long version) throws SQLException;

    /**
     * 校验原会话版本并保存本轮完整结果，成功后返回提交后的新版本。
     */
    ChatSession commit(ChatSession next) throws SQLException;
}
