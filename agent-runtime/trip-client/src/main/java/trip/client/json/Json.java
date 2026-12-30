package trip.client.json;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.Value;
import trip.BizException;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 仅用于对外协议及持久化。模型参数的类型错误不能被隐式转换成有效业务条件。
 */
public final class Json {
    private Json() {}

    /**
     * HTTP、模型协议和持久化共用的映射规则。统一使用下划线字段名和文本日期，拒绝重复键及隐式标量转换。
     */
    static final ObjectMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .addModule(new JavaTimeModule())
            .addModule(DomainJson.module())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .withCoercionConfig(LogicalType.Textual, c -> {
                for (CoercionInputShape shape : new CoercionInputShape[]{CoercionInputShape.Integer, CoercionInputShape.Float,
                        CoercionInputShape.Boolean}) c.setCoercion(shape, CoercionAction.Fail);
            })
            .build();

    /**
     * 工具声明读取解码器合并 Mix-in 后的属性，避免重复维护字段名和必填规则。
     */
    public static List<InputField> inputFields(Class<?> type) {
        BeanDescription bean = MAPPER.getDeserializationConfig().introspect(MAPPER.constructType(type));
        List<InputField> fields = new ArrayList<>();
        for (BeanPropertyDefinition property : bean.findProperties()) {
            if (!property.couldDeserialize() || !property.hasField()) continue;
            fields.add(inputField(property));
        }
        return fields;
    }

    /**
     * 同时提取 Java 属性名、协议字段名和泛型类型，供工具参数声明与实际解码对齐。
     */
    private static InputField inputField(BeanPropertyDefinition property) {
        Field field = property.getField().getAnnotated();
        return new InputField(field.getName(), property.getName(), field.getGenericType(),
                property.isRequired(), property.getMetadata().getDescription());
    }

    /**
     * 工具入参的字段描述，连接 Java 方法签名、对外名称和模型可见的参数约束。
     */
    @Value
    public static class InputField {
        /**
         * 用于定位 SDK 初始声明中的 Java 字段。
         */
        private String javaName;

        /**
         * 模型应提交的协议字段名称，可能与 Java 字段名不同。
         */
        private String name;
        private Type type;
        private boolean required;
        private String description;
    }

    /**
     * 模型有时会在完整 JSON 外包一层 Markdown 代码块。业务协议仍走严格解码。
     */
    public static <T> T readModelOutput(String raw, Class<T> type) {
        String text = raw.trim();
        String fence = "```";
        int firstLine = text.indexOf('\n');
        if (text.startsWith(fence) && text.endsWith(fence) && firstLine >= 0) {
            text = text.substring(firstLine + 1, text.length() - fence.length()).trim();
        }
        return decode(text, type, true);
    }

    /**
     * 按目标类型严格解析请求或持久化数据，不额外剥离 Markdown 标记。
     */
    public static <T> T read(String raw, Class<T> type) {
        return decode(raw, type, false);
    }

    /**
     * 统一拒绝空结果。只有模型输出的类型不匹配才会生成供下一次提取使用的纠错提示。
     */
    private static <T> T decode(String raw, Class<T> type, boolean modelOutput) {
        try {
            T value = MAPPER.readValue(raw, type);
            if (value == null) throw new BizException("请求内容不能为空。");
            return value;
        } catch (JsonProcessingException ex) {
            if (modelOutput && ex instanceof MismatchedInputException)
                throw correction((MismatchedInputException) ex);
            throw invalid(ex);
        }
    }

    /**
     * 仅给模型重试提供字段路径和类型，避免回显原值、解析器内部类名或任意文本。
     */
    private static BizException correction(MismatchedInputException error) {
        String path = safeFieldPath(error);
        if (path.isEmpty()) return invalid(error);
        if (error instanceof UnrecognizedPropertyException)
            return new BizException(path + " 不是此层允许的字段，请核对字段名及所在层级。");
        return typeCorrection(path, error.getTargetType());
    }

    /**
     * 从解析错误中提取受限的字段名和数组下标，无法安全表示时退回通用提示。
     */
    private static String safeFieldPath(JsonMappingException error) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference part : error.getPath()) {
            if (part.getIndex() >= 0) {
                path.append('[').append(part.getIndex()).append(']');
            } else {
                String field = part.getFieldName();
                if (field == null || !field.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) return "";
                if (path.length() > 0) path.append('.');
                path.append(field);
            }
        }
        return path.toString();
    }

    /**
     * 按目标类型给出期望格式，枚举值采用协议对外使用的名称。
     */
    private static BizException typeCorrection(String path, Class<?> target) {
        if (target == Integer.class || target == int.class)
            return new BizException(path + " 必须是 JSON 整数，不能加引号。");
        if (target == String.class) return new BizException(path + " 必须是 JSON 字符串。");
        if (target != null && target.isEnum()) {
            List<String> allowed = new ArrayList<>();
            for (Object value : target.getEnumConstants()) allowed.add(enumValue((Enum<?>) value));
            return new BizException(path + " 仅允许 " + String.join(", ", allowed));
        }
        return new BizException(path + " 的类型或取值不符合定义，请修正。");
    }

    /**
     * 兼容协议中已校验外层结构的片段，直接绑定到业务类型，无需转回字符串再解析。
     */
    static <T> T bind(JsonNode node, Class<T> type) {
        try {
            T value = MAPPER.treeToValue(node, type);
            if (value == null) throw new BizException("请求内容不能为空。");
            return value;
        } catch (JsonProcessingException ex) {
            throw invalid(ex);
        }
    }

    /**
     * 保留领域构造器抛出的业务提示，其余解析细节统一转换成参数错误。
     */
    private static BizException invalid(JsonProcessingException ex) {
        if (ex.getCause() instanceof BizException) return (BizException) ex.getCause();
        return new BizException("参数格式、类型或字段不符合定义，请按工具定义重新填写。");
    }

    /**
     * 工具声明与实际请求共享同一枚举编码（例如中文餐次）。
     */
    public static String enumValue(Enum<?> value) {
        return MAPPER.convertValue(value, String.class);
    }

    /**
     * LangGraph 的状态载荷保留嵌套 Map 类型，读取错误交给框架处理。
     */
    public static Map<String, Object> readMap(String raw) throws IOException {
        return MAPPER.readValue(raw, new TypeReference<Map<String, Object>>() {});
    }

    /**
     * 仅在需要逐层检查协议结构时读取动态节点，明确类型的业务数据再交给绑定逻辑。
     */
    static JsonNode parse(String raw) {
        try {
            return MAPPER.readTree(raw);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("JSON 格式错误", e);
        }
    }

    /**
     * 按同一套字段和枚举规则输出 JSON，供请求发送、上下文估算和状态保存复用。
     */
    public static String stringify(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("无法转换成 JSON", e);
        }
    }
}
