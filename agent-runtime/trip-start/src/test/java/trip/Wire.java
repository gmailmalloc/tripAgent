package trip;

import trip.client.json.Json;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 只用于协议断言和构造异常输入。业务行为测试使用对应 Java 模型。
 */
public final class Wire {
    private Wire() {}

    public static String json(Object value) {
        return Json.stringify(value);
    }

    public static Map<String, Object> object(String raw) {
        try {
            return Json.readMap(raw);
        } catch (IOException e) {
            throw new AssertionError("预期收到一个 JSON 对象", e);
        }
    }

    public static Map<String, Object> fields(Object value) {
        return object(json(value));
    }

    public static Map<String, Object> obj(Object... pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("字段名和值必须成对");
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put((String) pairs[i], pairs[i + 1]);
        }
        return fields;
    }

    public static List<Object> array(Object... values) {
        return new ArrayList<>(Arrays.asList(values));
    }

    /**
     * 即使期望值为 null，也要求响应中存在该字段。
     */
    public static Object at(Object root, String path) {
        if (!path.startsWith("/")) throw new IllegalArgumentException(path);
        Object value = root;
        for (String part : path.substring(1).split("/", -1)) {
            if (value instanceof List<?>) {
                value = list(value).get(Integer.parseInt(part));
            } else {
                Map<String, Object> fields = map(value);
                assertTrue(fields.containsKey(part), "缺少字段 " + path);
                value = fields.get(part);
            }
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object value) {
        return assertInstanceOf(Map.class, value);
    }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object value) {
        return assertInstanceOf(List.class, value);
    }

    public static String text(Object value) {
        return assertInstanceOf(String.class, value);
    }

    public static int integer(Object value) {
        return assertInstanceOf(Integer.class, value);
    }

    public static boolean bool(Object value) {
        return assertInstanceOf(Boolean.class, value);
    }
}
