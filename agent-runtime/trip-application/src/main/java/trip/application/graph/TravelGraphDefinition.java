package trip.application.graph;

import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import trip.application.graph.TravelState.Stage;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;
import static trip.application.graph.TravelState.Stage.*;

/**
 * 图只约束可达节点。每次运行绑定独立的回合工作区，边不调用外部服务。
 */
public final class TravelGraphDefinition {
    private TravelGraphDefinition() {}

    /**
     * 为当前回合绑定节点和检查点存储。graphSteps 限制整张图的推进步数，包含意图识别和工具执行。
     */
    static CompiledGraph<TravelState> build(TravelGraphRunner.Nodes nodes, BaseCheckpointSaver saver, int graphSteps)
            throws GraphStateException {
        StateGraph<TravelState> graph = new StateGraph<>(new TravelState.Codec());
        registerNodes(graph, nodes);
        connectStages(graph);
        return graph.compile(CompileConfig.builder().checkpointSaver(saver)
                .releaseThread(false).recursionLimit(graphSteps).build());
    }

    /**
     * 查询、澄清和固定工作流复用同一个执行方法，保留独立节点名以便观察和恢复。
     */
    private static void registerNodes(StateGraph<TravelState> graph, TravelGraphRunner.Nodes nodes)
            throws GraphStateException {
        register(graph, nodes, PREPARE, nodes::prepare);
        register(graph, nodes, INTENT, nodes::intent);
        register(graph, nodes, ROUTE, nodes::route);
        register(graph, nodes, MODEL, nodes::model);
        register(graph, nodes, TOOLS, nodes::tools);
        register(graph, nodes, WORKFLOW, nodes::workflow);
        register(graph, nodes, QUERY, nodes::workflow);
        register(graph, nodes, CLARIFY, nodes::workflow);
        register(graph, nodes, FINISH, nodes::finish);
    }

    /**
     * 阅读执行路径的入口。意图失败可回到 INTENT，规划时 MODEL 与 TOOLS 交替推进。
     * MODEL 也可以直接回到自身补充决策，所有正常完成的路径都经过 FINISH。
     */
    private static void connectStages(StateGraph<TravelState> graph) throws GraphStateException {
        graph.addEdge(START, PREPARE.id()).addEdge(PREPARE.id(), INTENT.id());
        routes(graph, INTENT, ROUTE, INTENT);
        routes(graph, ROUTE, MODEL, WORKFLOW, QUERY, CLARIFY, INTENT);
        routes(graph, MODEL, TOOLS, MODEL, FINISH);
        routes(graph, TOOLS, MODEL, FINISH);
        graph.addEdge(WORKFLOW.id(), FINISH.id()).addEdge(QUERY.id(), FINISH.id())
                .addEdge(CLARIFY.id(), FINISH.id()).addEdge(FINISH.id(), END);
    }

    /**
     * 统一经过 Nodes.invoke 执行节点，使时限检查和额度耗尽时的处理覆盖所有节点。
     */
    private static void register(StateGraph<TravelState> graph, TravelGraphRunner.Nodes nodes, Stage stage,
                                 TravelGraphRunner.Node action) throws GraphStateException {
        graph.addNode(stage.id(), node_async(ignored -> nodes.invoke(stage, action).asMap()));
    }

    /**
     * 将节点返回的阶段枚举名映射到图节点 ID，条件边只读取保存好的下一步。
     */
    private static void routes(StateGraph<TravelState> graph, Stage from, Stage... targets) throws GraphStateException {
        Map<String,String> choices = new LinkedHashMap<>();
        for (Stage target : targets) choices.put(target.name(), target.id());
        graph.addConditionalEdges(from.id(), edge_async(TravelState::getNext), choices);
    }
}
