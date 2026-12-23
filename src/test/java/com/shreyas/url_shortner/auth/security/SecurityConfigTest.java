package com.shreyas.url_shortner.auth.security;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.shreyas.url_shortner.auth.token.AccessTokenClaims;
import com.shreyas.url_shortner.auth.token.ExpiredAccessTokenException;
import com.shreyas.url_shortner.auth.token.JwtService;
import com.shreyas.url_shortner.auth.token.TokenConfiguration;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.controller.Controller;
import com.shreyas.url_shortner.url.controller.InstanceController;
import com.shreyas.url_shortner.url.controller.RedirectController;
import com.shreyas.url_shortner.url.dto.UrlResponse;
import com.shreyas.url_shortner.url.exception.GlobalExceptionHandler;
import com.shreyas.url_shortner.url.exception.UrlNotFoundException;
import com.shreyas.url_shortner.url.service.UrlManagementService;
import com.shreyas.url_shortner.url.service.RedisService;
import com.shreyas.url_shortner.url.service.RedisFallbackGuard;
import com.shreyas.url_shortner.url.service.UrlResolutionCache;

@WebMvcTest(controllers = {Controller.class, InstanceController.class, RedirectController.class})
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        RestAuthenticationEntryPoint.class,
        RestAccessDeniedHandler.class,
        SecurityErrorResponseWriter.class,
        TokenConfiguration.class,
        GlobalExceptionHandler.class,
        RedisFallbackGuard.class,
        UrlResolutionCache.class
})
class SecurityConfigTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private RedisService redisService;

    @MockitoBean
    private UrlRepository urlRepository;

    @MockitoBean
    private UrlManagementService urlManagementService;

    @MockitoBean
    private SqlReadinessService sqlReadinessService;

    @Test
    void protectedUrlApiRejectsRequestsWithoutAccessTokenAsJson401() throws Exception {
        mockMvc.perform(get("/api/v1/url"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"))
                .andExpect(jsonPath("$.message").value("Authentication required"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void staticDashboardEntryPointIsPublic() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk());
    }

    @Test
    void expiredAccessTokenReturnsJson401() throws Exception {
        when(jwtService.validateAccessToken("expired-token"))
                .thenThrow(new ExpiredAccessTokenException("expired"));

        mockMvc.perform(get("/api/v1/url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer expired-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("Unauthorized"));
    }

    @Test
    void nonAdminCannotAccessInternalDebugEndpoint() throws Exception {
        when(jwtService.validateAccessToken("user-token")).thenReturn(claims(Role.USER));

        mockMvc.perform(get("/internal/instance")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer user-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("Forbidden"))
                .andExpect(jsonPath("$.message").value("Access denied"));
    }

    @Test
    void adminCanAccessInternalDebugEndpoint() throws Exception {
        when(jwtService.validateAccessToken("admin-token")).thenReturn(claims(Role.ADMIN));

        mockMvc.perform(get("/internal/instance")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(content().string("UNKNOWN"));
    }

    @Test
    void userScopedUrlLookupReturns404ForAnotherUsersLink() throws Exception {
        when(jwtService.validateAccessToken("user-token")).thenReturn(claims(Role.USER));
        when(urlManagementService.getUrlById(44L, new AuthenticatedUser(42L, Role.USER)))
                .thenThrow(new UrlNotFoundException("URL not found"));

        mockMvc.perform(get("/api/v1/url/id/44")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer user-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        verify(urlManagementService).getUrlById(44L, new AuthenticatedUser(42L, Role.USER));
    }

    @Test
    void adminCanAccessUrlRegardlessOfOwner() throws Exception {
        when(jwtService.validateAccessToken("admin-token")).thenReturn(claims(Role.ADMIN));
        when(urlManagementService.getUrlById(44L, new AuthenticatedUser(42L, Role.ADMIN)))
                .thenReturn(new UrlResponse(44L, "Legacy", "https://example.com", "legacy1",
                        Instant.now(), null, null));

        mockMvc.perform(get("/api/v1/url/id/44")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shortCode").value("legacy1"));

        verify(urlManagementService).getUrlById(44L, new AuthenticatedUser(42L, Role.ADMIN));
    }

    @Test
    void publicAlphanumericRedirectUsesThePathPatternRoute() throws Exception {
        when(redisService.getResult("short123")).thenReturn(
                RedisService.RedisReadResult.hit("https://example.com/target"));

        mockMvc.perform(get("/short123"))
                .andExpect(status().isFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string(HttpHeaders.LOCATION, "https://example.com/target"));
    }

    @Test
    void nonAlphanumericSingleSegmentDoesNotUseThePublicRedirectMatcher() throws Exception {
        mockMvc.perform(get("/not-a-short-code"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    private AccessTokenClaims claims(Role role) {
        Instant now = Instant.now();
        return new AccessTokenClaims(42L, role, "test-jti", now, now.plusSeconds(900));
    }
}
