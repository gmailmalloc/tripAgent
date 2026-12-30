package trip.application.tool;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 仅可独立执行的只读查询可以合批，未声明时默认逐次观察。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface Step {
    /**
     * 向用户展示的步骤名称，供进度事件和执行记录使用。
     */
    String value();

    /**
     * 声明工具可否独立并发查询，绑定时会核对其依赖键和返回类型。
     */
    boolean batch() default false;
}
