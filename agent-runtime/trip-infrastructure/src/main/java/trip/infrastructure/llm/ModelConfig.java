package trip.infrastructure.llm;

import lombok.Value;
import trip.BizException;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 环境变量优先，密钥只用于模型网关的授权头。
 */
@Value
public class ModelConfig {
    /**
     * 由基础地址补全的对话请求地址，供模型网关直接发起 POST 请求。
     */
    private URI endpoint;
    private String model;

    /**
     * 只用于请求授权的服务端凭据，输出配置摘要时省略。
     */
    private String key;

    /**
     * 直接加载配置时，先读取文件中的候选值，再用同名环境变量覆盖并校验。
     */
    public static ModelConfig load(Path envFile, Map<String,String> environment) throws IOException {
        Map<String,String> values = readSettings(envFile);
        applyEnvironment(values, environment);
        return of(values.get("TRIP_BASE_URL"), values.get("TRIP_MODEL"), values.get("TRIP_API_KEY"));
    }

    private static Map<String,String> readSettings(Path envFile) throws IOException {
        Map<String,String> values = new HashMap<>();
        if (!Files.isRegularFile(envFile)) return values;
        for (String raw : Files.readAllLines(envFile)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.startsWith("export ")) line = line.substring(7).strip();
            int pos = line.indexOf('=');
            if (pos < 1) continue;
            String value = parseValue(line.substring(pos + 1).trim());
            values.put(line.substring(0, pos).trim(), value);
        }
        return values;
    }

    private static String parseValue(String value) {
        if (!value.startsWith("\"") && !value.startsWith("'")) return value.replaceFirst("\\s+#.*$", "");
        int end = value.indexOf(value.charAt(0), 1);
        if (end < 0) throw new BizException("模型配置存在未关闭的引号。");
        return value.substring(1, end);
    }

    private static void applyEnvironment(Map<String,String> values, Map<String,String> environment) {
        for (String name : Set.of("TRIP_BASE_URL", "TRIP_MODEL", "TRIP_API_KEY")) {
            String value = environment.getOrDefault(name, values.get(name));
            if (value == null || value.isBlank()) throw new BizException("缺少配置 " + name);
            values.put(name, value.trim());
        }
    }

    /**
     * 统一校验三项必需配置，去除首尾空白并生成最终请求地址。
     */
    public static ModelConfig of(String baseUrl, String model, String apiKey) {
        validateRequired(baseUrl, model, apiKey);
        return new ModelConfig(completionEndpoint(baseUrl), model.trim(), apiKey.trim());
    }

    private static void validateRequired(String baseUrl, String model, String apiKey) {
        if (baseUrl == null || baseUrl.isBlank()) throw new BizException("缺少配置 TRIP_BASE_URL");
        if (model == null || model.isBlank()) throw new BizException("缺少配置 TRIP_MODEL");
        if (apiKey == null || apiKey.isBlank()) throw new BizException("缺少配置 TRIP_API_KEY");
    }

    /**
     * 校验地址后追加对话接口路径。基础地址没有路径时自动补上版本前缀，已有路径按原值保留。
     */
    private static URI completionEndpoint(String baseUrl) {
        String base = baseUrl.trim().replaceAll("/+$", "");
        URI uri;
        try {
            uri = URI.create(base);
        } catch (IllegalArgumentException e) {
            throw new BizException("TRIP_BASE_URL 格式不正确");
        }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !allowedTransport(uri))
            throw new BizException("模型服务必须使用 HTTPS 或本机地址");
        return URI.create(base + (uri.getPath().isEmpty() ? "/v1" : "") + "/chat/completions");
    }

    /**
     * 远程端点要求 HTTPS，明文 HTTP 仅接受列出的本机地址。
     */
    private static boolean allowedTransport(URI uri) {
        return "https".equals(uri.getScheme()) || "http".equals(uri.getScheme())
                && Set.of("127.0.0.1", "localhost", "[::1]").contains(uri.getHost());
    }

    @Override public String toString() { return "ModelConfig[model=" + model + "]"; }
}
