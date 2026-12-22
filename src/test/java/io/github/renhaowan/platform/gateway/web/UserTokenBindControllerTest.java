package io.github.renhaowan.platform.gateway.web;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.renhaowan.platform.common.GlobalExceptionHandler;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerificationException;
import java.time.LocalDateTime;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 一次性绑定页接口：无效链接 400；提交成功不回显令牌；空令牌被校验拦截；OAuth 跳转安全。 */
class UserTokenBindControllerTest {

    private final UserTokenService service = mock(UserTokenService.class);
    private final UserTokenProperties properties = new UserTokenProperties();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        properties.setBindPageBaseUrl("https://platform.example.com/");
        mvc = MockMvcBuilders.standaloneSetup(new UserTokenBindController(service, properties))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void inspectReturnsDisplayInfoWithoutToken() throws Exception {
        when(service.inspectBindCode("code-1")).thenReturn(new UserTokenService.BindCodeView(
                "iot", "staff01", "zhang", "ACTIVE", LocalDateTime.of(2026, 12, 20, 10, 10),
                false, null));

        mvc.perform(get("/api/v1/user-tokens/bind/code-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.sourceKey").value("iot"))
                .andExpect(jsonPath("$.data.platformUsername").value("staff01"))
                .andExpect(jsonPath("$.data.backendUsername").value("zhang"));
    }

    @Test
    void invalidOrExpiredCodeReturns400() throws Exception {
        when(service.inspectBindCode("bad")).thenThrow(
                new IllegalArgumentException("绑定链接无效或已过期，请在飞书重新发送 /bind 获取新的链接"));

        mvc.perform(get("/api/v1/user-tokens/bind/bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value(org.hamcrest.Matchers.containsString("无效或已过期")));
    }

    @Test
    void blankTokenIsRejectedByValidation() throws Exception {
        mvc.perform(post("/api/v1/user-tokens/bind/code-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(service, never()).bind(anyString(), anyString());
    }

    @Test
    void bindReturnsBackendUsernameAndNeverEchoesSubmittedToken() throws Exception {
        when(service.bind("code-1", "secret-personal-token")).thenReturn(new UserTokenService.BindResult(
                "iot", "zhang", "ACTIVE", LocalDateTime.of(2026, 12, 20, 10, 0)));

        String body = mvc.perform(post("/api/v1/user-tokens/bind/code-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"secret-personal-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.backendUsername").value("zhang"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("secret-personal-token");
    }

    @Test
    void verificationFailureMessageIsReturnedWithoutLeakingDetails() throws Exception {
        when(service.bind("code-1", "bad-token")).thenThrow(
                new IllegalArgumentException("个人令牌无效或已过期，请检查后重试"));

        String body = mvc.perform(post("/api/v1/user-tokens/bind/code-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"bad-token\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("个人令牌无效或已过期，请检查后重试"))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("http://");
    }

    @Test
    void oauthAuthorizeRedirectsToProvider() throws Exception {
        when(service.startOAuth("code-1"))
                .thenReturn("https://iot.example.com/oauth/authorize?response_type=code&state=s1");

        mvc.perform(get("/api/v1/user-tokens/oauth/authorize").param("code", "code-1"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location",
                        "https://iot.example.com/oauth/authorize?response_type=code&state=s1"));
    }

    @Test
    void oauthAuthorizeFailureRedirectsBackToBindPageWithSafeMessage() throws Exception {
        when(service.startOAuth("bad"))
                .thenThrow(new IllegalArgumentException("绑定链接无效或已过期，请在飞书重新发送 /bind 获取新的链接"));

        mvc.perform(get("/api/v1/user-tokens/oauth/authorize").param("code", "bad"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", Matchers.allOf(
                        Matchers.startsWith("https://platform.example.com/bind-token?oauth=error"),
                        Matchers.containsString("message="))));
    }

    @Test
    void oauthCallbackSuccessRedirectsToBindPageWithResult() throws Exception {
        when(service.completeOAuth("s1", "auth-code", null)).thenReturn(new UserTokenService.BindResult(
                "iot", "zhang", "ACTIVE", LocalDateTime.of(2026, 12, 20, 10, 0)));

        mvc.perform(get("/api/v1/user-tokens/oauth/callback")
                        .param("state", "s1")
                        .param("code", "auth-code"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location",
                        "https://platform.example.com/bind-token?oauth=success&sourceKey=iot&username=zhang"));
    }

    @Test
    void oauthCallbackFailureRedirectsWithEncodedMessageWithoutInternalDetails() throws Exception {
        when(service.completeOAuth("s1", "bad", null))
                .thenThrow(new UserTokenVerificationException("授权令牌校验失败，请重新发起绑定",
                        UserTokenVerificationException.Kind.TOKEN_INVALID));

        mvc.perform(get("/api/v1/user-tokens/oauth/callback")
                        .param("state", "s1")
                        .param("code", "bad"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", Matchers.allOf(
                        Matchers.startsWith("https://platform.example.com/bind-token?oauth=error"),
                        Matchers.containsString("message="),
                        Matchers.not(Matchers.containsString("http://")))));
    }
}
