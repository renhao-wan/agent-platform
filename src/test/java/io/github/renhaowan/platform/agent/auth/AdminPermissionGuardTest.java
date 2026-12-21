package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

class AdminPermissionGuardTest {

    static class GuardedHandler {
        @RequiresPermission("admin:users")
        void users() {
        }

        @RequiresPermission("admin:typo")
        void typo() {
        }

        void undeclared() {
        }

        @Anonymous
        void anonymousAdmin() {
        }
    }

    @RequiresPermission("admin:tools")
    static class ToolHandler {
        void list() {
        }
    }

    private static HandlerMethod handler(Class<?> type, String name) throws NoSuchMethodException {
        Object bean;
        try {
            bean = type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        for (var method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                return new HandlerMethod(bean, method);
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static RequestMappingHandlerMapping mapping(Map<String, HandlerMethod> entries) {
        RequestMappingHandlerMapping mapping = mock(RequestMappingHandlerMapping.class);
        Map<RequestMappingInfo, HandlerMethod> methods = new LinkedHashMap<>();
        for (Map.Entry<String, HandlerMethod> e : entries.entrySet()) {
            methods.put(RequestMappingInfo.paths(e.getKey()).build(), e.getValue());
        }
        when(mapping.getHandlerMethods()).thenReturn(methods);
        return mapping;
    }

    @Test
    void declaredAdminHandlersPass() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/users", handler(GuardedHandler.class, "users"),
                "/admin/tools", handler(ToolHandler.class, "list"),
                "/api/v1/chat", handler(GuardedHandler.class, "undeclared")));

        assertThatCode(() -> new AdminPermissionGuard(mapping).run(null)).doesNotThrowAnyException();
    }

    @Test
    void adminHandlerWithoutRequiresPermissionFailsStartup() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/users/undeclared", handler(GuardedHandler.class, "undeclared")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("@RequiresPermission");
    }

    @Test
    void anonymousAdminHandlerStillNeedsRequiresPermission() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/anon", handler(GuardedHandler.class, "anonymousAdmin")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unknownPermissionCodeFailsStartup() throws Exception {
        RequestMappingHandlerMapping mapping = mapping(Map.of(
                "/admin/typo", handler(GuardedHandler.class, "typo")));

        assertThatThrownBy(() -> new AdminPermissionGuard(mapping).run(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("admin:typo");
    }
}
