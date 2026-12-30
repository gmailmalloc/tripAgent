package trip.application.graph;

import lombok.Value;
import org.bsc.langgraph4j.serializer.plain_text.PlainTextStateSerializer;
import org.bsc.langgraph4j.state.AgentState;
import trip.client.json.Json;

import java.io.IOException;
import java.util.Map;

/**
 * 只有图版本、回合标识、可序列化工作快照和下一分支进入存储，不持久化连接或 Spring Bean。
 */
public final class TravelState extends AgentState {
    /**
     * 图内的阶段标识。枚举名用于选择分支，小写形式用于注册节点，DONE 表示结果已经就绪。
     */
    enum Stage {
        PREPARE, INTENT, ROUTE, MODEL, TOOLS, WORKFLOW, QUERY, CLARIFY, FINISH, DONE;

        String id() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    /**
     * 框架状态中保存序列化回合草稿的键。
     */
    private static final String FRAME = "frame";

    /**
     * 条件边据此选择下一节点。
     */
    private static final String NEXT = "next";

    public TravelState(Map<String, Object> data) { super(data); }
    public String getNext() { return this.<String>value(NEXT).orElseThrow(); }

    /**
     * 每次从框架状态反序列化独立的回合对象，避免修改已冻结的快照。
     */
    public TurnFrame getFrame() { return Json.read(this.<String>value(FRAME).orElseThrow(), TurnFrame.class); }

    /**
     * 节点返回时冻结工作区，避免后续节点修改同一个 TurnFrame。仅交给框架时展开为状态更新。
     */
    @Value
    static class Update {
        private String frame;
        private String next;

        Update(TurnFrame frame, Stage next) {
            this.frame = Json.stringify(frame);
            this.next = next.name();
        }

        Map<String, Object> asMap() {
            return Map.of(FRAME, frame, NEXT, next);
        }
    }

    /**
     * 供 LangGraph4j 保存和恢复状态的 JSON 编解码器，读写双方使用同一组状态键。
     */
    public static final class Codec extends PlainTextStateSerializer<TravelState> {
        public Codec() { super(TravelState::new); }
        @Override public String contentType() { return "application/json"; }
        @Override public String writeDataAsString(TravelState value) { return Json.stringify(value.data()); }
        @Override public TravelState readDataFromString(String raw) throws IOException {
            return new TravelState(Json.readMap(raw));
        }
    }
}
