package trip.application.tool;

import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.agent.tool.ToolSpecifications;
import dev.langchain4j.model.chat.request.json.*;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema.Builder;
import lombok.Value;
import trip.application.agent.AgentContext;
import trip.application.tool.ToolCallGuard.Key;
import trip.application.tool.TripTools.*;
import trip.client.api.ToolContract.Input;
import trip.client.api.ToolContract;
import trip.client.dto.ToolDependencies;
import trip.client.json.Json;
import trip.domain.planning.TripEvaluation;
import trip.domain.ticket.TicketAvailability;

import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 一个工具只有一个入口。LangChain4j 从 @Tool 方法生成声明，同一参数类型负责实际解码。
 */
@Value
class ToolBinding<I extends Input, R> {
    /**
     * 按工具名建立绑定表。类初始化时扫描工具方法，缺少绑定或声明不匹配会立即报错。
     */
    private static final Map<String, ToolBinding<?, ?>> ALL = Arrays.stream(TripTools.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Tool.class))
            .map(ToolBinding::from)
            .collect(Collectors.toUnmodifiableMap(binding -> binding.getSpecification().name(), Function.identity()));

    static ToolBinding<?, ?> find(String name) { return ALL.get(name); }

    /**
     * 按工具名排序生成稳定的声明列表，具体能向模型开放哪些工具由本轮决策决定。
     */
    static List<ToolSpecification> specifications() {
        return ALL.values().stream().map(ToolBinding::getSpecification)
                .sorted(Comparator.comparing(ToolSpecification::name)).toList();
    }

    /**
     * 模型参数要解码成的 Java 类型，无参工具也使用明确的空参数类型。
     */
    private Class<I> inputType;

    /**
     * 实际业务返回类型，用于校验方法签名和恢复只读查询缓存。
     */
    private Class<R> outputType;

    /**
     * 将已解码的参数交给对应的 {@link TripTools} 方法。
     */
    private BiFunction<TripTools, I, R> handler;

    /**
     * 把业务返回值包装成可生成模型回执、展示步骤并更新上下文的结果。
     */
    private Function<R, ? extends ToolResult<R>> result;

    /**
     * 从参数和工作副本提取查询依赖，用于合批去重和结果复用。试算工具不提供此函数。
     */
    private BiFunction<I, AgentContext, ToolDependencies> dependencies;

    /**
     * 展示给模型的工具名称、用途和参数约束。
     */
    private ToolSpecification specification;

    /**
     * 提供进度名称并声明是否允许作为独立查询并行执行。
     */
    private Step step;

    static final class NoArguments implements Input {}

    private static boolean validRequest(Class<?> type) {
        return !type.isPrimitive() && !type.isInterface() && !type.isArray() && type != String.class;
    }

    /**
     * 反射仅提取 SDK 声明。参数、实际方法和结果处理在编译期配对。
     */
    private static ToolBinding<?, ?> from(Method method) {
        switch (method.getAnnotation(Tool.class).name()) {
            case ToolContract.SEARCH_ATTRACTIONS:
                return read(method, NoArguments.class, AttractionOptions.class,
                        (tools, ignored) -> tools.searchAttractions(), ToolResult.Attractions::new, ToolCallGuard::attractions);
            case ToolContract.CHECK_TICKETS:
                return read(method, NoArguments.class, TicketAvailability.class,
                        (tools, ignored) -> tools.checkTickets(), ToolResult.Tickets::new, ToolCallGuard::tickets);
            case ToolContract.SEARCH_HOTELS:
                return read(method, NoArguments.class, HotelOptions.class,
                        (tools, ignored) -> tools.searchHotels(), ToolResult.Hotels::new, ToolCallGuard::hotels);
            case ToolContract.FIND_RESTAURANTS:
                return read(method, NoArguments.class, RestaurantOptions.class,
                        (tools, ignored) -> tools.restaurants(), ToolResult.Restaurants::new, ToolCallGuard::restaurants);
            case ToolContract.EVALUATE_ITINERARY:
                return bind(method, EvaluateItineraryRequest.class, TripEvaluation.class,
                        TripTools::evaluateItinerary, ToolResult.Evaluation::new);
            default:
                throw new IllegalStateException("工具缺少参数和结果绑定 " + method);
        }
    }

    private static <I extends Input, R> ToolBinding<I, R> bind(Method method, Class<I> input, Class<R> output,
            BiFunction<TripTools, I, R> handler, Function<R, ? extends ToolResult<R>> result) {
        return create(method, input, output, handler, result, null);
    }

    private static <I extends Input, R> ToolBinding<I, R> read(Method method, Class<I> input, Class<R> output,
            BiFunction<TripTools, I, R> handler, Function<R, ? extends ToolResult.Read<R>> result,
            BiFunction<I, AgentContext, ToolDependencies> dependencies) {
        return create(method, input, output, handler, result, dependencies);
    }

    /**
     * 从方法注解生成工具说明，核对输入输出，再将参数结构调整为客户端约定的格式。
     */
    private static <I extends Input, R> ToolBinding<I,R> create(Method method, Class<I> input, Class<R> output,
            BiFunction<TripTools,I,R> handler, Function<R,? extends ToolResult<R>> result,
            BiFunction<I,AgentContext,ToolDependencies> dependencies) {
        ToolSpecification spec = ToolSpecifications.toolSpecificationFrom(method);
        Step step = validateSignature(method, input, output, dependencies != null);
        JsonObjectSchema params = parameters(input, spec);
        return new ToolBinding<>(input, output, handler, result, dependencies, spec.toBuilder().parameters(params).build(), step);
    }

    /**
     * 核对方法实际签名与绑定表，只有声明可合批的查询才应配置依赖键。
     */
    private static Step validateSignature(Method method, Class<?> input, Class<?> output, boolean batch) {
        Step step = method.getAnnotation(Step.class);
        boolean noArguments = input == NoArguments.class;
        if (step == null || step.batch() != batch || method.getReturnType() != output
                || method.getParameterCount() != (noArguments ? 0 : 1)
                || !noArguments && method.getParameterTypes()[0] != input)
            throw new IllegalStateException("工具声明与输入输出类型不一致 " + method);
        return step;
    }

    /**
     * 现有协议直接接收参数字段，不增加外层 request。
     */
    private static JsonObjectSchema parameters(Class<?> input, ToolSpecification spec) {
        if (input == NoArguments.class) return JsonObjectSchema.builder().additionalProperties(false).build();
        JsonSchemaElement root = spec.parameters().properties().values().iterator().next();
        return requestSchema(input, (JsonObjectSchema) root);
    }

    /**
     * 适配旧协议中的 snake_case、中文枚举、可选补丁和 ISO 日期。
     */
    private static JsonObjectSchema requestSchema(Class<?> type, JsonObjectSchema generated) {
        Builder builder = JsonObjectSchema.builder().additionalProperties(false);
        List<String> required = new ArrayList<>();
        for (Json.InputField field : Json.inputFields(type)) {
            if (field.isRequired()) required.add(field.getName());
            builder.addProperty(field.getName(), adapt(field.getType(), generated.properties().get(field.getJavaName()),
                    field.getDescription()));
        }
        return builder.required(required).build();
    }

    /**
     * 递归处理数组、嵌套对象与枚举，让模型看到的字段类型与参数解码约定一致。
     */
    private static JsonSchemaElement adapt(Type type, JsonSchemaElement generated, String description) {
        if (generated instanceof JsonArraySchema && type instanceof ParameterizedType) {
            Type itemType = ((ParameterizedType) type).getActualTypeArguments()[0];
            JsonSchemaElement items = adapt(itemType, ((JsonArraySchema) generated).items(), null);
            return JsonArraySchema.builder().description(description).items(items).build();
        }
        if (type == LocalDate.class || generated instanceof JsonStringSchema)
            return JsonStringSchema.builder().description(description).build();
        if (type instanceof Class<?>) {
            Class<?> raw = (Class<?>) type;
            if (raw.isEnum()) return enumSchema(raw, description);
            if (generated instanceof JsonObjectSchema && validRequest(raw))
                return requestSchema(raw, (JsonObjectSchema) generated).toBuilder().description(description).build();
        }
        return scalarSchema(type, generated, description);
    }

    private static JsonEnumSchema enumSchema(Class<?> type, String description) {
        List<String> values = Arrays.stream(type.getEnumConstants())
                .map(value -> Json.enumValue((Enum<?>) value)).toList();
        return JsonEnumSchema.builder().enumValues(values).description(description).build();
    }

    private static JsonSchemaElement scalarSchema(Type type, JsonSchemaElement generated, String description) {
        if (generated instanceof JsonIntegerSchema) return JsonIntegerSchema.builder().description(description).build();
        if (generated instanceof JsonBooleanSchema) return JsonBooleanSchema.builder().description(description).build();
        throw new IllegalStateException("未支持的工具参数类型 " + type);
    }

    /**
     * 按绑定的请求类型解析模型参数，执行和计算缓存键共用同一份结果。
     */
    I decode(String arguments) {
        return Json.read(arguments, inputType);
    }

    /**
     * 根据工具名和业务依赖生成查询键，返回空值表示必须实际执行。
     */
    Key key(Input input, AgentContext state) {
        return dependencies == null ? null : Key.of(specification.name(), dependencies.apply(inputType.cast(input), state));
    }

    /**
     * 调用绑定的业务方法，并把结果包装成对应的工具回执对象。
     */
    ToolResult<R> invoke(TripTools tools, Input input) {
        return result.apply(handler.apply(tools, inputType.cast(input)));
    }

    ToolResult.Read<?> query(TripTools tools, Input input) {
        if (!step.batch()) throw new IllegalStateException("该工具不能作为独立查询");
        return asRead(invoke(tools, input));
    }

    /**
     * 使用当前工具的返回类型解析检查点回执，恢复只读结果时无需再次请求供应商。
     */
    ToolResult.Read<?> restore(ToolCallGuard.Read item) {
        if (!step.batch()) throw new IllegalStateException("无效的工具检查点");
        R value = Json.read(item.getPayload(), outputType);
        return asRead(result.apply(value));
    }

    private static ToolResult.Read<?> asRead(ToolResult<?> value) {
        if (!(value instanceof ToolResult.Read<?>)) throw new IllegalStateException("工具未返回只读结果");
        return (ToolResult.Read<?>) value;
    }
}
