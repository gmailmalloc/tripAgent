package trip.client.json;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import static com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.ANY;
import static com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility.NONE;

/**
 * 仅对需要特殊字段规则的类型生效，普通对象沿用 JavaBeans 默认映射。
 */
public final class JsonShape {
    private JsonShape() {}

    /**
     * 只持久化字段。写入快照时跳过派生 getter，避免访问外部资源。
     */
    @JsonAutoDetect(fieldVisibility = ANY, getterVisibility = NONE, isGetterVisibility = NONE)
    public interface FieldsOnly {}

    /**
     * 按字段输出快照时省略空内容，避免无数据的集合改变原有协议形状。
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public interface NonEmptyFields extends FieldsOnly {}

    /**
     * 仅在读取执行额度快照时兼容旧版统计字段。其他未知字段仍按原有规则处理。
     */
    @JsonIgnoreProperties({"estimated", "cache_hits", "rejections"})
    public interface ExecutionUsage {}

    /**
     * 未提供的可选字段不写入 JSON，保留显式给出的零值和空集合。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public interface NonNull {}
}
