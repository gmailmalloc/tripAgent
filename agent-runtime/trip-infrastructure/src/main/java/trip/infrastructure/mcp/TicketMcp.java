package trip.infrastructure.mcp;

import trip.BizException;
import trip.application.config.AgentSettings;
import trip.client.json.Json;
import trip.client.json.TicketMcpJson.Id;
import trip.client.json.TicketMcpJson.Incoming;
import trip.client.json.TicketMcpJson.Method;
import trip.client.json.TicketMcpJson;
import trip.domain.planning.TravelPolicy;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;
import trip.infrastructure.gatewayimpl.SimulationCatalog;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static java.nio.charset.StandardCharsets.UTF_8;
import static trip.client.json.TicketMcpJson.UNAVAILABLE;

/**
 * 仅按需启动本机只读查票工具。客户端和子进程通过 MCP stdio 交换 UTF-8 JSON-RPC 行。
 */
public final class TicketMcp {
    /**
     * 父进程通过此环境变量传入当前供给规则，子进程无需读取模型配置。
     */
    private static final String POLICY_ENV = "TRIP_MCP_POLICY";

    /**
     * 服务端按这份规则计算模拟余票，查询不改变库存。
     */
    private final TravelPolicy policy;

    public TicketMcp() { this(SimulationCatalog.load().getPolicy()); }
    private TicketMcp(TravelPolicy policy) { this.policy = policy; }

    public static TicketAvailability check(TicketQuery query) {
        return check(SimulationCatalog.load().getPolicy(), query);
    }

    public static TicketAvailability check(TravelPolicy policy, TicketQuery query) {
        return check(policy, query, AgentSettings.load());
    }

    /**
     * 一次查票启动一个本机子进程，完成握手和工具调用后回收进程。
     * 超时和中断均进入清理路径，中断时同时恢复调用线程的中断标记。
     */
    public static TicketAvailability check(TravelPolicy policy, TicketQuery query, AgentSettings settings) {
        if (query == null) throw new BizException("查询门票需要目的地、具体日期、天数和人数。");
        ProcessBuilder command = ticketCommand(policy);
        try {
            Process process = command.start();
            try {
                return queryProcess(process, query, settings);
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException("查票已中断。");
        } catch (TimeoutException e) {
            throw new BizException(504, "查票超时，请稍后重试。");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BizException) throw (BizException) e.getCause();
            throw new BizException(502, UNAVAILABLE);
        } catch (IOException e) {
            throw new BizException(502, UNAVAILABLE);
        }
    }

    /**
     * 按打包方式选择 Java 启动命令，清空继承的环境变量，只向查票进程传递模拟规则。
     */
    private static ProcessBuilder ticketCommand(TravelPolicy policy) {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        /*
         * Spring Boot JAR 通过 JarLauncher 加载嵌套依赖，IDE 和测试保留普通类路径。
         */
        boolean packaged = TicketMcp.class.getResource("TicketMcp.class").toString().contains("!/BOOT-INF/");
        ProcessBuilder command = packaged
                ? new ProcessBuilder(javaBin, "-jar", classpath, "--ticket-mcp")
                : new ProcessBuilder(javaBin, "-cp", classpath, TicketMcp.class.getName());
        /*
         * 子进程只接收本次模拟供给快照，不继承服务端模型凭据。
         */
        command.environment().clear();
        command.environment().put(POLICY_ENV, Json.stringify(policy));
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        return command;
    }

    /**
     * 独立线程处理标准输入输出。先限定协议交互时长，再等待子进程正常退出。
     */
    private static TicketAvailability queryProcess(Process process, TicketQuery query, AgentSettings settings)
            throws InterruptedException, ExecutionException, TimeoutException {
        FutureTask<TicketAvailability> rpc = new FutureTask<>(() -> exchange(process, query));
        new Thread(rpc, "ticket-mcp-stdio").start();
        TicketAvailability result = rpc.get(settings.getMcpTimeout(), TimeUnit.SECONDS);
        if (!process.waitFor(settings.getMcpExit(), TimeUnit.SECONDS) || process.exitValue() != 0)
            throw new BizException(502, UNAVAILABLE);
        return result;
    }

    /**
     * 先通过 {@link #handshake} 核对协议和可用工具，再发起查票。按请求编号、查询条件和预订状态核对回执。
     */
    private static TicketAvailability exchange(Process process, TicketQuery query) throws IOException {
        try (BufferedReader in = process.inputReader(UTF_8); BufferedWriter out = process.outputWriter(UTF_8)) {
            handshake(in, out);
            write(out, TicketMcpJson.call(3, query));
            TicketAvailability ticket = TicketMcpJson.readTicket(in.readLine(), 3);
            if (!query.equals(ticket.getQuery()) || ticket.isReserved())
                throw new BizException(502, "查票结果与请求不匹配。");
            return ticket;
        }
    }

    /**
     * 先协商协议版本，发送初始化完成通知，再获取工具列表并核对查票工具声明。
     */
    private static void handshake(BufferedReader in, BufferedWriter out) throws IOException {
        write(out, TicketMcpJson.initialize(1));
        TicketMcpJson.verifyHandshake(in.readLine(), 1);
        write(out, TicketMcpJson.initialized());
        write(out, TicketMcpJson.listTools(2));
        TicketMcpJson.verifyTools(in.readLine(), 2);
    }

    /**
     * 每条 JSON-RPC 消息独占一行，立即刷新以免对端一直等待。
     */
    private static void write(BufferedWriter out, String message) throws IOException {
        out.write(message);
        out.write('\n');
        out.flush();
    }

    /**
     * 子进程只在 stdout 输出协议行，stdin 关闭即退出。
     */
    public static void main(String[] args) throws IOException {
        String raw = System.getenv(POLICY_ENV);
        TicketMcp server = raw == null ? new TicketMcp() : new TicketMcp(Json.read(raw, TravelPolicy.class));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, UTF_8));
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(System.out, UTF_8));
        for (String line; (line = in.readLine()) != null;) {
            String response = server.receive(line);
            if (response != null) write(out, response);
        }
    }

    /**
     * 服务端已接受初始化请求，等待客户端发送初始化完成通知。
     */
    private boolean initialized;

    /**
     * 已完成初始化握手，允许处理工具发现和调用。
     */
    private boolean ready;

    /**
     * 子进程逐行解码消息。通知无需响应，工具请求只有在握手完成后才能进入 {@link #dispatch}。
     */
    String receive(String line) {
        Incoming request;
        try {
            request = TicketMcpJson.decode(line);
        } catch (IllegalArgumentException e) {
            return TicketMcpJson.error(null, -32700, "JSON 格式错误");
        }
        if (request == null) return TicketMcpJson.error(null, -32600, "无效的请求");
        if (request.getId() == null) {
            if (initialized && request.getMethod() == Method.INITIALIZED) ready = true;
            return null;
        }
        if (request.getMethod() == Method.INITIALIZE && !initialized) return initialize(request);
        if (!ready) return TicketMcpJson.error(request.getId(), -32002, "查票服务尚未初始化");
        return dispatch(request);
    }

    /**
     * 先检查初始化参数，成功后标记已初始化并返回服务端能力。
     */
    private String initialize(Incoming request) {
        if (request.getProblem() != null) return TicketMcpJson.error(request.getId(), -32602, request.getProblem());
        initialized = true;
        return TicketMcpJson.hello(request.getId());
    }

    /**
     * 区分列出工具、实际查票、未知工具和未知方法，为不同错误返回对应的协议响应。
     */
    private String dispatch(Incoming request) {
        Id id = request.getId();
        switch (request.getMethod()) {
            case LIST: return TicketMcpJson.tools(id);
            case UNKNOWN_TOOL: return TicketMcpJson.error(id, -32602, "未知的工具");
            case CALL: return ticketResponse(request);
            default: return TicketMcpJson.error(id, -32601, "未知的方法");
        }
    }

    /**
     * 将有效的查票请求交给模拟规则。参数或业务校验失败时返回工具错误结果。
     */
    private String ticketResponse(Incoming request) {
        Id id = request.getId();
        if (request.getProblem() != null) return TicketMcpJson.failure(id, request.getProblem());
        try {
            return TicketMcpJson.ticket(id, policy.check(request.getQuery()));
        } catch (BizException e) {
            return TicketMcpJson.failure(id, e.getMessage());
        }
    }
}
