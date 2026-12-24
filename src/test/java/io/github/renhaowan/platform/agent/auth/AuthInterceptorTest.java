package io.github.renhaowan.platform.agent.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

@ExtendWith(MockitoExtension.class)
class AuthInterceptorTest {

    private static final String SECRET = "unit-test-secret-0123456789abcdef0123456789abcdef";

    @Mock
    private RbacService rbacService;

    private final JwtService jwtService = new JwtService(SECRET);
    private AuthInterceptor interceptor;

    @BeforeEach
    void setUp() {
        interceptor = new AuthInterceptor(jwtService, rbacService);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    static class SampleHandler {
        @Anonymous
        void anonymous() {
        }

        @RequiresPermission("admin:users")
        void users() {
        }

        @RequiresPermission({"admin:rbac", "admin:users"})
        void either() {
        }

        void plain() {
        }
    }

    @RequiresPermission("admin:rbac")
    static class AnnotatedTypeHandler {
        void inherited() {
        }

        @RequiresPermission("admin:audit")
        void overridden() {
        }
    }

    @Anonymous
    static class AnonymousTypeHandler {
        void open() {
        }
    }

    private static HandlerMethod handler(Object bean, String methodName) throws NoSuchMethodException {
        for (java.lang.reflect.Method method : bean.getClass().getDeclaredMethods()) {
            if (method.getName().equals(methodName)) {
                return new HandlerMethod(bean, method);
            }
        }
        throw new NoSuchMethodException(methodName);
    }

    private MockHttpServletRequest request(String uri, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (token != null) {
            request.addHeader(AuthInterceptor.HEADER_AUTHORIZATION, AuthInterceptor.BEARER_PREFIX + token);
        }
        return request;
    }

    @Test
    void anonymousHandlerSkipsTokenAndRbacLookup() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/api/v1/auth/login", null), response,
                handler(new SampleHandler(), "anonymous"));

        assertThat(allowed).isTrue();
        verify(rbacService, never()).loadPrincipal(anyLong());
    }

    @Test
    void classLevelAnonymousSkipsTokenAndRbacLookup() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/api/v1/user-tokens/bind/abc", null), response,
                handler(new AnonymousTypeHandler(), "open"));

        assertThat(allowed).isTrue();
        verify(rbacService, never()).loadPrincipal(anyLong());
    }

    @Test
    void afterConcurrentHandlingStartedClearsContext() throws Exception {
        UserContext.set(UserPrincipal.businessOnly(7L, "zhang", Set.of("STAFF"), Set.of()));
        assertThat(UserContext.get()).isNotNull();

        interceptor.afterConcurrentHandlingStarted(request("/api/v1/chat", null),
                new MockHttpServletResponse(), handler(new SampleHandler(), "plain"));

        assertThat(UserContext.get()).isNull();
    }

    @Test
    void missingOrInvalidOrDisabledTokenYields401() throws Exception {
        MockHttpServletResponse missing = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", null), missing,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(missing.getStatus()).isEqualTo(401);

        MockHttpServletResponse invalid = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", "not-a-jwt"), invalid,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(invalid.getStatus()).isEqualTo(401);

        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.empty());
        MockHttpServletResponse disabled = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", jwtService.issue(7L, "console")), disabled,
                handler(new SampleHandler(), "plain"))).isFalse();
        assertThat(disabled.getStatus()).isEqualTo(401);
        assertThat(disabled.getContentAsString()).contains("account disabled");
    }

    @Test
    void plainApiHandlerOnlyRequiresLoginAndSetsContext() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(7L, "zhang", Set.of("STAFF"), Set.of())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/api/v1/me", jwtService.issue(7L, "feishu")), response,
                handler(new SampleHandler(), "plain"));

        assertThat(allowed).isTrue();
        assertThat(UserContext.get().username()).isEqualTo("zhang");
        assertThat(UserContext.get().clientId()).isEqualTo("feishu");
        interceptor.afterCompletion(request("/api/v1/me", null), response,
                handler(new SampleHandler(), "plain"), null);
        assertThat(UserContext.get()).isNull();
    }

    @Test
    void missingPermissionYields403WithCodeText() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.businessOnly(7L, "zhang", Set.of("STAFF"), Set.of("booking:list"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/users", jwtService.issue(7L, "console")), response,
                handler(new SampleHandler(), "users"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("权限不足：需要 admin:users 权限");
    }

    @Test
    void wildcardExactAndPrefixGrantPass() throws Exception {
        for (String granted : Set.of("*", "admin:users", "admin:*")) {
            UserContext.clear();
            when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                    UserPrincipal.platformOnly(7L, "zhang", Set.of("ADMIN"), Set.of(granted))));
            MockHttpServletResponse response = new MockHttpServletResponse();

            boolean allowed = interceptor.preHandle(request("/admin/users", jwtService.issue(7L, "console")),
                    response, handler(new SampleHandler(), "users"));

            assertThat(allowed).as("granted=%s", granted).isTrue();
        }
    }

    @Test
    void methodAnnotationOverridesClassAndIsOrSemantics() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.platformOnly(7L, "a", Set.of("STAFF"), Set.of("admin:users"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/rbac/roles", jwtService.issue(7L, "console")),
                response, handler(new SampleHandler(), "either"));

        assertThat(allowed).as("admin:users 满足 OR 之一").isTrue();
    }

    @Test
    void classLevelAnnotationIsInheritedAndMethodOverridesIt() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.platformOnly(7L, "a", Set.of("ADMIN"), Set.of("admin:audit"))));
        MockHttpServletResponse inherited = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/admin/x", jwtService.issue(7L, "console")), inherited,
                handler(new AnnotatedTypeHandler(), "inherited"))).isFalse();
        assertThat(inherited.getStatus()).isEqualTo(403);

        MockHttpServletResponse overridden = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/admin/x", jwtService.issue(7L, "console")), overridden,
                handler(new AnnotatedTypeHandler(), "overridden"))).isTrue();
    }

    @Test
    void adminHandlerWithoutPermissionAnnotationIsRejected() throws Exception {
        when(rbacService.loadPrincipal(7L)).thenReturn(Optional.of(
                UserPrincipal.platformOnly(7L, "a", Set.of("ADMIN"), Set.of("*"))));
        MockHttpServletResponse response = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(request("/admin/undeclared", jwtService.issue(7L, "console")),
                response, handler(new SampleHandler(), "plain"));

        assertThat(allowed).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    void nonHandlerMethodPassesThrough() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request("/api/v1/chat", null), response, new Object())).isTrue();
    }
}
