package com.bit.scmu_taotao.interceptor;

import com.bit.scmu_taotao.util.TokenUtil;
import com.bit.scmu_taotao.util.UserContext;
import com.bit.scmu_taotao.util.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.regex.Pattern;

/**
 * 登录拦截器
 * 校验请求头中的 Token 是否有效
 */
@Component
@Slf4j
public class LoginInterceptor implements HandlerInterceptor {

    @Autowired
    private TokenUtil tokenUtil;

    // ObjectMapper 作为工具类直接实例化，无需依赖 Spring 容器
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final Pattern GOODS_DETAIL = Pattern.compile("/goods/[0-9]+");
    private static final Pattern USER_HOME = Pattern.compile("/user/[^/;]+/home");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String method = request.getMethod();
        String path = requestPath(request);
        String token = request.getHeader("Authorization");
        log.info("收到请求：{}，path={}，携带凭据={}", method, path, hasText(token));

        // 放行预检请求，避免 CORS 失败
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }

        // 公开 GET 也解析有效凭据，以便应用当前用户的黑名单。
        if (trySetUserContextFromToken(token, path) || isPublicGet(method, path)) {
            return true;
        }

        log.warn("Token 无效或缺失，拦截请求：{} {}", method, path);
        writeUnauthorized(response);
        return false;
    }

    /** 前缀映射优先取容器提供的相对路径。默认映射下 servletPath 可能就是完整业务路径。 */
    private String requestPath(HttpServletRequest request) {
        String path = request.getPathInfo();
        if (path == null || path.isEmpty()) {
            path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
            String servletPath = request.getServletPath();
            if (hasText(servletPath) && path.startsWith(servletPath + "/")) {
                path = path.substring(servletPath.length());
            }
        }
        return UrlPathHelper.defaultInstance.removeSemicolonContent(path);
    }

    private boolean isPublicGet(String method, String path) {
        return "GET".equalsIgnoreCase(method) && (
                "/goods".equals(path)
                || "/goods/categories".equals(path)
                || "/goods/search".equals(path)
                || GOODS_DETAIL.matcher(path).matches()
                || USER_HOME.matcher(path).matches());
    }

    private boolean trySetUserContextFromToken(String token, String path) {
        if (!hasText(token)) {
            return false;
        }
        String cleanToken = token.startsWith("Bearer ") ? token.substring(7) : token;
        // 这里从 Redis 拿到的是 generateAdminToken 存入的 "ADMIN:admin01" 或者原有的 "2023001"
        String rawValue = tokenUtil.validateToken(cleanToken);

        if (!hasText(rawValue)) {
            return false;
        }
        rawValue = rawValue.replace("\"", "");
        boolean isAdminPath = "/admin".equals(path) || path.startsWith("/admin/"); // 判断是否是管理端接口
        boolean isAdminToken = rawValue.startsWith("ADMIN:"); // 判断是否是管理员 Token
        // 逻辑 A：访问管理端接口，但不是管理员 Token -> 拒绝
        if (isAdminPath && !isAdminToken) {
            log.warn("学生 Token 企图访问管理端接口: {}", path);
            return false;
        }
        // 逻辑 B：管理员 Token 访问学生端接口 -> 允许（方便测试），但要去掉前缀
        // 逻辑 C：正常的学生 Token 访问学生接口 -> 允许
        String finalId = isAdminToken ? rawValue.substring("ADMIN:".length()) : rawValue;
        // 统一注入上下文，业务代码拿到的 ID 永远是不带前缀的纯 ID
        if (!hasText(finalId)) {
            return false;
        }
        UserContext.setUserId(finalId);
        return true;
    }

    private boolean hasText(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private void writeUnauthorized(HttpServletResponse response) throws Exception {
        response.setStatus(401);
        response.setContentType("application/json;charset=UTF-8");
        Result result = Result.fail(401, "未登录或登录已过期");
        try (PrintWriter writer = response.getWriter()) {
            writer.write(objectMapper.writeValueAsString(result));
            writer.flush();
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) throws Exception {
        // 请求结束后清理 ThreadLocal，防止内存泄漏
        UserContext.remove();
    }
}
