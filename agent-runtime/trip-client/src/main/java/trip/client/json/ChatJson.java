package trip.client.json;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.node.ObjectNode;
import trip.client.dto.CompletionChunk;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;

/**
 * 模型协议的兼容处理只在客户端执行，网络读取错误与协议错误分开传递。
 */
public final class ChatJson {
    private ChatJson() {}

    /**
     * 从响应流读取一个完整对象，将格式错误转换为协议异常，底层读取异常继续向上传递。
     */
    public static CompletionChunk read(Reader source) throws IOException {
        try {
            return Json.MAPPER.readValue(source, CompletionChunk.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模型响应格式错误", e);
        }
    }

    /**
     * 解析单个 SSE 数据分片，事件前缀和结束标记已由上层处理。
     */
    public static CompletionChunk read(String line) throws IOException {
        return read(new StringReader(line));
    }

    /**
     * 只补齐空参数声明缺少的两个字段，不改变 SDK 提供的字段顺序和约束。
     */
    public static final class ToolSchema extends JsonSerializer<String> {
        /**
         * 把 SDK 生成的函数声明写成嵌套 JSON 对象，避免再次编码成带转义符的字符串。
         */
        @Override
        public void serialize(String raw, JsonGenerator out, SerializerProvider provider) throws IOException {
            JsonNode function = Json.parse(raw);
            if (!function.isObject()) throw new IllegalArgumentException("工具声明必须是 JSON 对象。");
            completeParameters(function.get("parameters"));
            out.writeTree(function);
        }

        private void completeParameters(JsonNode node) {
            if (!(node instanceof ObjectNode)) return;
            ObjectNode parameters = (ObjectNode) node;
            if (!parameters.has("properties")) parameters.putObject("properties");
            if (!parameters.has("required")) parameters.putArray("required");
        }
    }

    /**
     * 函数参数既可能是分片字符串，也可能是一次返回的完整对象。
     */
    public static final class Arguments extends JsonDeserializer<String> {
        /**
         * 原样保留参数字符串分片，遇到完整对象时转为 JSON 文本，供上层统一组装。
         */
        @Override
        public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) return parser.getText();
            JsonNode value = context.readTree(parser);
            return value.isObject() ? Json.stringify(value) : value.asText();
        }
    }

    /**
     * 不将可选用量中的字符串、浮点或越界计数强转为有效值。
     */
    public static final class OptionalUsage extends JsonDeserializer<CompletionChunk.Usage> {
        /**
         * 仅在输入计数为正且输出计数非负时采信供应商用量，否则留给调用方本地估算。
         */
        @Override
        public CompletionChunk.Usage deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.isExpectedStartObjectToken()) {
                parser.skipChildren();
                return null;
            }
            int input = 0;
            int output = -1;
            Integer reasoning = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String key = parser.currentName();
                if ("completion_tokens_details".equals(key)) {
                    parser.nextToken();
                    JsonNode details = context.readTree(parser);
                    JsonNode value = details == null ? null : details.get("reasoning_tokens");
                    if (value != null && value.isInt() && value.intValue() >= 0) reasoning = value.intValue();
                    continue;
                }
                if (!nextIsInteger(parser)) {
                    parser.skipChildren();
                    continue;
                }
                if ("prompt_tokens".equals(key)) input = parser.getIntValue();
                if ("completion_tokens".equals(key)) output = parser.getIntValue();
            }
            if (reasoning != null && reasoning > output) reasoning = null;
            return input > 0 && output >= 0 ? new CompletionChunk.Usage(input, output, reasoning) : null;
        }

        private boolean nextIsInteger(JsonParser parser) throws IOException {
            return parser.nextToken() == JsonToken.VALUE_NUMBER_INT && parser.getNumberType() == JsonParser.NumberType.INT;
        }
    }

    /**
     * 只区分是否有错误，避免向上层暴露网关私有信息。
     */
    public static final class ErrorFlag extends JsonDeserializer<Boolean> {
        @Override
        public Boolean deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            parser.skipChildren();
            return Boolean.TRUE;
        }
    }
}
