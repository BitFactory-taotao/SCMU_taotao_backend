package com.bit.scmu_taotao.interceptor;

import com.bit.scmu_taotao.config.WebConfig;
import com.bit.scmu_taotao.util.TokenUtil;
import com.bit.scmu_taotao.util.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.util.ServletRequestPathUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoginInterceptorTest {
    private final LoginInterceptor login = new LoginInterceptor();
    private final TokenUtil tokens = mock(TokenUtil.class);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(login, "tokenUtil", tokens);
        when(tokens.validateToken("student")).thenReturn("u01");
        when(tokens.validateToken("manager")).thenReturn("\"ADMIN:a01\"");
    }

    @AfterEach
    void clearContext() {
        UserContext.remove();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/goods", "/goods/categories", "/goods/search", "/goods/23", "/user/u_03/home"})
    void publicGetWorksAcrossServletMappings(String path) throws Exception {
        check(request("", "", path, null), null, true, null);
        check(request("/campus", path, path, null), null, true, null);
        check(request("/campus", "/custom/v2", path, path), "Bearer student", true, "u01");
        check(request("/campus", "/custom/v2", path, null), "invalid", true, null);
        check(request("", "/custom/v2", path, null), "student", true, "u01");

        var post = request("/campus", "/custom/v2", path, null);
        post.setMethod("POST");
        check(post, null, false, null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/admin/goods", "/admin/goods/categories", "/other/goods/search",
            "/private/goods/23", "/private/user/u01/home", "/goods/12/edit", "/goods/abc",
            "/goods/search/", "/user/a/b/home", "/user//home", "/goods/draft", "/goods/23/trade",
            "/other/ws/messages", "/wsadmin", "/ws/other", "/ws/messagesX"})
    void similarPathsRequireAuthentication(String path) throws Exception {
        check(request("", "", path, null), null, false, null);
        check(request("/root", "/custom", path, null), "bad", false, null);
        check(request("/root", "/custom", path, path), null, false, null);
    }

    @Test
    void adminBoundaryIsRelativeToServletAndUsesWholeSegments() throws Exception {
        for (String path : List.of("/admin", "/admin/goods", "/admin/goods/search", "/admin/users/risk/list")) {
            check(request("/app", "/custom", path, null), "Bearer student", false, null);
            check(request("/app", "/custom", path, path), "student", false, null);
            check(request("/app", "/custom", path, null), "Bearer manager", true, "a01");
        }
        check(request("/admin", "/admin/api", "/user/info", null), "student", true, "u01");
        check(request("", "", "/user/admin/home", null), "student", true, "u01");
        check(request("", "", "/administrator", null), "student", true, "u01");
        check(request("", "", "/user/info", null), "manager", true, "a01");
        check(request("", "", "/user/info", null), "invalid", false, null);
    }

    @Test
    void emptyIdentityCannotAuthenticate() throws Exception {
        when(tokens.validateToken("empty")).thenReturn("\"\"");
        when(tokens.validateToken("emptyAdmin")).thenReturn("ADMIN:");
        check(request("", "", "/user/info", null), "empty", false, null);
        check(request("", "", "/admin/goods", null), "emptyAdmin", false, null);
    }

    @Test
    void preflightDoesNotValidateCredentials() throws Exception {
        var options = request("/root", "/custom", "/admin/goods", null);
        options.setMethod("OPTIONS");
        check(options, "invalid", true, null);
        verifyNoInteractions(tokens);
    }

    @Test
    void webSocketExclusionIsLimitedToTheRegisteredEndpoint() {
        class Registry extends InterceptorRegistry {
            MappedInterceptor mapping() {
                return (MappedInterceptor) getInterceptors().get(0);
            }
        }
        WebConfig config = new WebConfig();
        ReflectionTestUtils.setField(config, "loginInterceptor", login);
        Registry registry = new Registry();
        config.addInterceptors(registry);
        MappedInterceptor mapping = registry.mapping();
        for (String path : List.of("/ws/messages", "/ws/messages/info", "/ws/messages/123/session/websocket",
                "/ws/other", "/admin/ws/messages", "/ws/messagesX")) {
            var request = new MockHttpServletRequest("GET", path);
            ServletRequestPathUtils.parseAndCache(request);
            boolean handshake = path.equals("/ws/messages") || path.startsWith("/ws/messages/");
            assertEquals(!handshake, mapping.matches(request), path);
        }
    }

    @ParameterizedTest
    @CsvSource({",,false", "bad,token=student,false", ",token=student,true", "Bearer student,,true"})
    void webSocketHandshakeValidatesHeaderBeforeQuery(String header, String query, boolean expected) {
        var handshake = new WebSocketAuthHandshakeInterceptor();
        ReflectionTestUtils.setField(handshake, "tokenUtil", tokens);
        var request = new MockHttpServletRequest("GET", "/ws/messages");
        request.setQueryString(query);
        if (header != null) {
            request.addHeader("Authorization", header);
        }
        var response = new MockHttpServletResponse();
        Map<String, Object> attributes = new HashMap<>();
        boolean allowed = handshake.beforeHandshake(new ServletServerHttpRequest(request),
                new ServletServerHttpResponse(response), mock(WebSocketHandler.class), attributes);
        assertEquals(expected, allowed);
        assertEquals(expected ? 200 : 401, response.getStatus());
        assertEquals(expected ? "u01" : null, attributes.get("userId"));
    }

    private MockHttpServletRequest request(String context, String servlet, String path, String info) {
        String uri = context + (servlet.equals(path) ? "" : servlet) + path;
        var request = new MockHttpServletRequest("GET", uri);
        request.setContextPath(context);
        request.setServletPath(servlet);
        request.setPathInfo(info);
        return request;
    }

    private void check(MockHttpServletRequest request, String token, boolean allowed, String userId) throws Exception {
        if (token != null) {
            request.addHeader("Authorization", token);
        }
        var response = new MockHttpServletResponse();
        assertEquals(allowed, login.preHandle(request, response, this), request.getRequestURI());
        assertEquals(allowed ? 200 : 401, response.getStatus());
        assertEquals(userId, UserContext.getUserId());
        if (allowed) {
            login.afterCompletion(request, response, this, null);
        }
        assertNull(UserContext.getUserId());
    }
}
