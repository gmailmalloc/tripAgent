package trip.client.json;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 仅由 Web 容器导入，Spring MVC 复用与 SQLite、工具相同的协议映射。
 */
@Configuration(proxyBeanMethods = false)
public final class WebJsonConfiguration {
    /**
     * 将客户端共用的映射器注册到 Spring MVC，避免同一对象在普通响应和流式事件中出现两套字段名。
     */
    @Bean
    public ObjectMapper objectMapper() {
        return Json.MAPPER;
    }
}
