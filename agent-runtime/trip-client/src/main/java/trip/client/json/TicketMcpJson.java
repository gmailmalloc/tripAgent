package trip.client.json;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Value;
import trip.BizException;
import trip.client.api.ToolContract;
import trip.domain.ticket.TicketAvailability;
import trip.domain.ticket.TicketQuery;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;
import static java.util.Collections.singletonList;

/**
 * 查票子进程的 MCP stdio 协议。只有解码器检查动态的 JSON-RPC 信封和参数形状。
 */
public final class TicketMcpJson {
    /**
     * JSON-RPC 信封版本，用于检查请求与响应的外层结构。
     */
    private static final String RPC = "2.0";

    /**
     * 此次握手使用的 MCP 协议版本，与外层 JSON-RPC 版本分开校验。
     */
    private static final String VERSION = "2025-11-25";

    /**
     * 本机票务进程唯一公开的工具名，声明和实际调用共用这一标识。
     */
    private static final String TOOL = ToolContract.CHECK_TICKETS;
    public static final String UNAVAILABLE = "查票服务暂时不可用，请稍后重试。";

    private TicketMcpJson() {}

    /**
     * 主进程发出的请求或通知。通知省略编号，对端无需返回响应。
     */
    @Value
    @JsonInclude(NON_NULL)
    private static class Request<P> {
        private String jsonrpc;
        private Integer id;
        private String method;
        private P params;
    }

    @Value
    private static class Peer {
        private String name;
        private String version;
    }

    @Value
    private static class ToolCapabilities {
        @JsonProperty("listChanged") private boolean listChanged;
    }

    @Value
    private static class Capabilities {
        @JsonInclude(NON_NULL) private ToolCapabilities tools;
    }

    /**
     * 握手请求和响应共用的参数结构，分别携带客户端信息和服务端信息。
     */
    @Value
    @JsonInclude(NON_NULL)
    private static class Handshake {
        @JsonProperty("protocolVersion") private String protocolVersion;
        private Capabilities capabilities;
        @JsonProperty("clientInfo") private Peer clientInfo;
        @JsonProperty("serverInfo") private Peer serverInfo;
    }

    /**
     * 工具调用的参数外层，工具名称固定，四项查票条件由主进程从行程派生。
     */
    @Value
    private static class Arguments {
        private String name;
        private TicketQuery arguments;
    }

    /**
     * 声明客户端身份、协议版本和能力，发起本次票务会话的初始化。
     */
    public static String initialize(int id) {
        Handshake params = new Handshake(VERSION, new Capabilities(null), new Peer("trip-agent", "1.0"), null);
        return Json.stringify(new Request<>(RPC, id, "initialize", params));
    }

    /**
     * 握手响应通过校验后发送单向通知，告知服务端可以处理工具请求。
     */
    public static String initialized() {
        return Json.stringify(new Request<>(RPC, null, "notifications/initialized", null));
    }

    /**
     * 获取当前进程公开的工具清单，调用前先核对查票工具是否存在。
     */
    public static String listTools(int id) {
        return Json.stringify(new Request<>(RPC, id, "tools/list", Collections.emptyMap()));
    }

    /**
     * 把已经确定的查票条件封装为 MCP 工具调用，请求编号用于核对本次响应。
     */
    public static String call(int id, TicketQuery query) {
        return Json.stringify(new Request<>(RPC, id, "tools/call", new Arguments(TOOL, query)));
    }

    /**
     * 检查协议标识、请求编号、结果结构和错误字段，防止将其他请求的响应当成本次结果。
     */
    private static JsonNode result(String line, int id) {
        JsonNode response = Json.parse(line);
        if (!RPC.equals(response.path("jsonrpc").asText()) || !response.path("id").isInt()
                || response.path("id").intValue() != id || !response.path("result").isObject() || response.has("error")) {
            throw new BizException(502, UNAVAILABLE);
        }
        return response.get("result");
    }

    /**
     * 核对服务端返回的 MCP 版本及工具能力，再继续发现工具。
     */
    public static void verifyHandshake(String line, int id) {
        JsonNode hello = result(line, id);
        if (!VERSION.equals(hello.path("protocolVersion").asText()) || !hello.at("/capabilities/tools").isObject()) {
            throw new BizException(502, UNAVAILABLE);
        }
    }

    /**
     * 本地模拟服务只应公布一个查票工具，名称或数量不匹配时停止调用。
     */
    public static void verifyTools(String line, int id) {
        JsonNode tools = result(line, id).path("tools");
        if (tools.size() != 1 || !TOOL.equals(tools.at("/0/name").asText())) throw new BizException(502, UNAVAILABLE);
    }

    /**
     * 先区分协议失败与工具处理失败，再从结构化结果中读取余票信息。
     */
    public static TicketAvailability readTicket(String line, int id) {
        JsonNode response = result(line, id);
        if (response.path("isError").asBoolean()) throw new BizException("模拟供应商不支持这组查询。");
        JsonNode data = response.path("structuredContent");
        validateTicketFields(data);
        return Json.bind(data, TicketAvailability.class);
    }

    /**
     * 在绑定业务对象前确认关键布尔值和单价类型，避免缺失字段被当作默认值。
     */
    private static void validateTicketFields(JsonNode data) {
        if (!data.isObject() || !data.path("available").isBoolean() || !data.path("reserved").isBoolean()
                || !data.path("unit_cny").isIntegralNumber())
            throw new BizException(502, UNAVAILABLE);
    }

    /**
     * 请求编号必须原样回传，字符串 "3" 与数字 3 是不同的编号。
     */
    public interface Id {}
    @Value
    private static class TextId implements Id {
        @JsonValue private String value;
    }

    @Value
    private static class NumberId implements Id {
        @JsonValue private BigInteger value;
    }

    public enum Method { INITIALIZE, INITIALIZED, LIST, CALL, UNKNOWN_TOOL, UNKNOWN }

    /**
     * 解码后的请求交给子进程处理，协议解析与初始化状态检查分开。
     */
    @Value
    public static class Incoming {
        /**
         * 通知不携带编号，其余请求保留客户端给定的编号类型和值。
         */
        private Id id;
        private Method method;
        private TicketQuery query;

        /**
         * 暂存参数错误，由子进程根据握手状态和请求方法选择响应方式。
         */
        private String problem;
    }

    /**
     * 非法信封返回 null。参数错误延后交给连接处理，避免越过握手顺序校验。
     */
    public static Incoming decode(String line) {
        JsonNode request = Json.parse(line);
        if (!RPC.equals(request.path("jsonrpc").asText()) || !request.path("method").isTextual()) return null;
        JsonNode rawId = request.get("id");
        Id id = requestId(rawId);
        if (rawId != null && id == null) return null;
        return decodeMethod(id, request.get("method").textValue(), request.path("params"));
    }

    /**
     * 只接受字符串和整数编号，保留原有类型供响应原样回传。
     */
    private static Id requestId(JsonNode rawId) {
        if (rawId == null) return null;
        if (rawId.isTextual()) return new TextId(rawId.textValue());
        if (rawId.isIntegralNumber()) return new NumberId(rawId.bigIntegerValue());
        return null;
    }

    /**
     * 按协议方法选择解码逻辑，未知方法和未知工具分别标记。
     */
    private static Incoming decodeMethod(Id id, String method, JsonNode params) {
        switch (method) {
            case "notifications/initialized": return new Incoming(id, Method.INITIALIZED, null, null);
            case "initialize": return decodeHandshake(id, params);
            case "tools/list": return new Incoming(id, Method.LIST, null, null);
            case "tools/call": return decodeCall(id, params);
            default: return new Incoming(id, Method.UNKNOWN, null, null);
        }
    }

    /**
     * 核对客户端初始化参数的基本结构，服务端支持的协议版本由握手响应声明。
     */
    private static Incoming decodeHandshake(Id id, JsonNode params) {
        boolean valid = params.path("protocolVersion").isTextual() && params.path("capabilities").isObject()
                && params.path("clientInfo").isObject();
        return new Incoming(id, Method.INITIALIZE, null, valid ? null : "缺少初始化参数");
    }

    /**
     * 先识别工具名，再检查四个参数并绑定查票请求。参数失败仍保留请求编号供返回错误。
     */
    private static Incoming decodeCall(Id id, JsonNode params) {
        if (!TOOL.equals(params.path("name").asText())) return new Incoming(id, Method.UNKNOWN_TOOL, null, null);
        JsonNode args = params.path("arguments");
        try {
            if (!args.isObject() || args.size() != 4) throw new BizException("查票参数不匹配");
            return new Incoming(id, Method.CALL, Json.bind(args, TicketQuery.class), null);
        } catch (BizException e) {
            return new Incoming(id, Method.CALL, null, e.getMessage());
        }
    }

    /**
     * 服务端的 JSON-RPC 响应结构，同一编号对应正常结果或协议错误。
     */
    @Value
    private static class Reply<R> {
        private String jsonrpc;
        private Id id;
        @JsonInclude(NON_NULL) private R result;
        @JsonInclude(NON_NULL) private Fault error;
    }

    @Value
    private static class Fault {
        private int code;
        private String message;
    }

    /**
     * 构造协议层错误响应，供非法请求、未知方法或握手顺序错误等情况使用。
     */
    public static String error(Id id, int code, String message) {
        return Json.stringify(new Reply<>(RPC, id, null, new Fault(code, message)));
    }

    /**
     * 返回服务端身份和工具能力，客户端据此检查协议版本和工具支持。
     */
    public static String hello(Id id) {
        Handshake result = new Handshake(VERSION, new Capabilities(new ToolCapabilities(false)),
                null, new Peer("trip-tickets", "1.0"));
        return Json.stringify(new Reply<>(RPC, id, result, null));
    }

    @Value
    @JsonInclude(NON_NULL)
    private static class Property {
        private String type;
        private String format;
        private Integer minimum;
    }

    @Value
    private static class Schema {
        private String type;
        @JsonProperty("additionalProperties") private boolean additionalProperties;
        private List<String> required;
        private Map<String, Property> properties;
    }

    @Value
    private static class ToolHints {
        @JsonProperty("readOnlyHint") private boolean readOnlyHint;
    }

    @Value
    private static class Tool {
        private String name;
        private String description;
        @JsonProperty("inputSchema") private Schema inputSchema;
        private ToolHints annotations;
    }

    @Value
    private static class ToolList {
        private List<Tool> tools;
    }

    /**
     * 声明唯一的只读查票工具，要求产品、日期、场次、人数四个字段，禁止附加参数。
     */
    public static String tools(Id id) {
        Map<String, Property> fields = new LinkedHashMap<>();
        fields.put("product", new Property("string", null, null));
        fields.put("date", new Property("string", "date", null));
        fields.put("session", new Property("string", null, null));
        fields.put("qty", new Property("integer", null, 1));
        Schema schema = new Schema("object", false, new ArrayList<>(fields.keySet()), fields);
        Tool tool = new Tool(TOOL, "查询模拟余票，不锁票、不下单。", schema, new ToolHints(true));
        return Json.stringify(new Reply<>(RPC, id, new ToolList(singletonList(tool)), null));
    }

    @Value
    private static class Content {
        private String type;
        private String text;
    }

    /**
     * 工具执行结果同时支持文本展示和结构化读取，工具失败时通过错误标记告知调用方。
     */
    @Value
    private static class CallResult {
        private List<Content> content;
        @JsonProperty("structuredContent") @JsonInclude(NON_NULL) private TicketAvailability structuredContent;
        @JsonProperty("isError") private boolean error;
    }

    /**
     * 成功查票时同时返回可读文本与结构化回执，主进程从后者恢复票务对象。
     */
    public static String ticket(Id id, TicketAvailability value) {
        return callResult(id, Json.stringify(value), value);
    }

    /**
     * 调用已到达查票工具但参数或业务规则不满足时，在工具结果中报告失败。
     */
    public static String failure(Id id, String message) {
        return callResult(id, message, null);
    }

    /**
     * 用相同请求编号返回工具结果。有票务对象时表示查询完成，是否有票由回执中的可售状态决定。
     */
    private static String callResult(Id id, String text, TicketAvailability ticket) {
        CallResult result = new CallResult(singletonList(new Content("text", text)), ticket, ticket == null);
        return Json.stringify(new Reply<>(RPC, id, result, null));
    }
}
