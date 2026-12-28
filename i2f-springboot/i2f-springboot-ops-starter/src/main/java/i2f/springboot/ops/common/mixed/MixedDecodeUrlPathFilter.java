package i2f.springboot.ops.common.mixed;

import i2f.springboot.ops.common.OpsConsts;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * @author Ice2Faith
 * @date 2026/12/16 19:17
 * @desc
 */
@Data
@NoArgsConstructor
public class MixedDecodeUrlPathFilter extends OncePerRequestFilter {
    protected String basePath = OpsConsts.DEFAULT_BASE_URL;
    protected String mixedSubPath = "/api";
    public static final String ATTR_KEY_RAW_REQUEST_URI = "x_raw_request_uri";

    public String getApiPrefix() {
        return combinePath(basePath, mixedSubPath);
    }

    public String combinePath(String basePath, String subPath) {
        if (basePath == null) {
            basePath = "/";
        }
        if (subPath == null) {
            subPath = "/";
        }
        String ret = basePath + subPath;
        ret = ret.replace("//", "/");
        if (!ret.startsWith("/")) {
            ret = "/" + ret;
        }
        if (!ret.endsWith("/")) {
            ret = ret + "/";
        }
        return ret;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        String requestUri = request.getRequestURI(); // 包含 contextPath
        String contextPath = request.getContextPath();
        String pathWithinApp = requestUri.substring(contextPath.length()); // 去掉 contextPath 后的路径

        String apiPrefix = getApiPrefix();

        // 情况 1：是 /xps/api/{hex} 请求 → 解码后转发
        if (pathWithinApp.startsWith(apiPrefix)) {
            setRawRequestURI(request);

            String hex = pathWithinApp.substring(apiPrefix.length());
            // 注意：这里使用 URLDecoder 还是自定义 hex 解码，取决于你的编码规则
            // 示例使用简单 hex 解码：每两位 hex 字符 → 一个字节
            String mixedText = new String(Base64.getUrlDecoder().decode(hex), StandardCharsets.UTF_8);
            String decodedPath = mix_decode(mixedText);


            // 构造目标路径：/xps + decodedPath（例如 /xps/app/list）
            String targetPath = combinePath(basePath, decodedPath);
            if (targetPath.endsWith("/")) {
                targetPath = targetPath.substring(0, targetPath.length() - 1);
            }

            // 关键：转发时必须使用相对于 contextPath 的路径
            request.getRequestDispatcher(targetPath).forward(request, response);
            return; // 终止后续 Filter 链，不再执行
        }

        // 情况 2：不是 /xps/api/ 请求
        // 判断是否为“由 API 转发而来的 FORWARD 请求”
        // 如果是 FORWARD 类型，说明请求已经过上述转发逻辑，放行让目标资源（如 Spring MVC Controller）处理
        if (request.getDispatcherType() == javax.servlet.DispatcherType.FORWARD) {
            filterChain.doFilter(request, response);
            return;
        }

        // 不是接口请求，也就是静态资源，直接放行
        if (HttpMethod.GET.matches(request.getMethod())
                || HttpMethod.HEAD.matches(request.getMethod())
                || HttpMethod.OPTIONS.matches(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        // 情况 3：既不是 API 请求，也不是转发请求 → 直接 404
        response.sendError(HttpServletResponse.SC_NOT_FOUND);

    }

    public String mix_encode(String str, String salt) {
        if (str == null || str.isEmpty() || salt == null || salt.isEmpty()) {
            return str;
        }
        StringBuilder ret = new StringBuilder();
        int j = 0;
        for (int i = 0; i < str.length(); i++) {
            ret.append(salt.charAt(j));
            ret.append(str.charAt(i));
            j = (j + 1) % salt.length();
        }
        ret.append(salt.charAt(j));
        return ret.toString();
    }

    /**
     * @param str {string}
     * @returns {string}
     */
    public String mix_decode(String str) {
        if (str == null || str.isEmpty()) {
            return str;
        }
        StringBuilder ret = new StringBuilder();
        for (int i = 1; i < str.length() - 1; i += 2) {
            ret.append(str.charAt(i));
        }
        return ret.toString();
    }

    public void setRawRequestURI(HttpServletRequest request) {
        String rawRequestUri = request.getRequestURI();
        request.setAttribute(ATTR_KEY_RAW_REQUEST_URI, rawRequestUri);
    }

    public static String getRawRequestURI(HttpServletRequest originRequest) {
        String attr = (String) originRequest.getAttribute(ATTR_KEY_RAW_REQUEST_URI);
        if (attr != null) {
            return attr;
        }
        return originRequest.getRequestURI();
    }
}
