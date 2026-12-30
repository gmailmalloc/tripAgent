package trip.application.port;

import lombok.Value;
import trip.application.graph.GraphRun;

import java.sql.SQLException;

/**
 * 每份会话最多有一条可续跑的工作记录。仅允许对同一会话版本的同一条输入续跑。
 */
public interface RunRegistry {
    /**
     * 供会话服务展示和核对的恢复信息，完整图状态由检查点保存。
     */
    @Value
    public static class Recovery {
        private String runId;
        private String text;
        private String status;
    }

    /**
     * 登记本次执行，续跑时须核对会话版本、用户原文和指定的任务编号。
     */
    GraphRun begin(String sessionId, long version, String text, String resumeId) throws SQLException;

    /**
     * 按会话与版本查找仍有效的运行记录，供恢复、取消及提交前检查。
     */
    Recovery find(String sessionId, long version) throws SQLException;

    /**
     * 更新运行阶段。标记为 READY 时结果已算出，仍需提交会话。
     */
    void mark(GraphRun run, String status);

    /**
     * 会话提交成功后清理对应任务和检查点。
     */
    void complete(GraphRun run);

    /**
     * 放弃已取消的运行及其检查点，不把工作副本写入会话。
     */
    void cancel(GraphRun run);

    /**
     * 按会话清理关联任务，删除会话等场景无需先取得执行图对象。
     */
    void remove(String sessionId) throws SQLException;
}
