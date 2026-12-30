package trip.domain.conversation;

/**
 * 会话只持有行程与预订的标识，不负责保存其他聚合的内容。
 */
public interface ChatSessionRepository {
    /**
     * 只读取会话聚合，应用层根据其中的标识另行加载行程和预订。
     */
    ChatSession find(String id);

    /**
     * 新建时 expectedVersion 为 -1，更新时传入读到的会话版本。
     */
    void save(ChatSession session, long expectedVersion);

    void delete(String id, long expectedVersion);
}
