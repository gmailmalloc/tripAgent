package trip.adapter.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import trip.client.json.WebJson;

import java.io.IOException;

/**
 * 保留原有本机与同源限制，错误响应同样禁止缓存。
 */
@Component
public class LocalRequestFilter extends OncePerRequestFilter {
    /**
     * 先禁止缓存，再按 Host 和来源信息校验请求。只有通过检查的请求才进入控制器。
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        String host = request.getHeader("Host");
        String origin = request.getHeader("Origin");
        String site = request.getHeader("Sec-Fetch-Site");
        if (!localHost(host)) {
            reject(response, 400, "无效的主机名。");
        } else if (!sameOrigin(host, origin, site)) {
            reject(response, 403, "仅允许同源请求。");
        } else {
            chain.doFilter(request, response);
        }
    }

    /**
     * 只接受本机回环地址或 localhost，可携带端口。
     */
    private boolean localHost(String host) {
        return host != null && host.matches("(?i)(127\\.0\\.0\\.1|localhost)(:[0-9]{1,5})?");
    }

    /**
     * 请求携带来源头时校验其值，允许未发送这些头的本机客户端访问。
     */
    private boolean sameOrigin(String host, String origin, String site) {
        return (origin == null || origin.equals("http://" + host))
                && (site == null || site.equals("same-origin") || site.equals("none"));
    }

    private void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getOutputStream().write(WebJson.error(message));
    }
}
