package com.shreyas.url_shortner.auth.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.auth.AuthResult;
import com.shreyas.url_shortner.auth.AuthService;
import com.shreyas.url_shortner.auth.security.AuthenticatedUser;
import com.shreyas.url_shortner.auth.token.RefreshTokenProperties;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.web.dto.AuthResponse;
import com.shreyas.url_shortner.auth.web.dto.LoginRequest;
import com.shreyas.url_shortner.auth.web.dto.UserResponse;

class AuthControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    private AuthService authService;
    private AuthController authController;

    @BeforeEach
    void setUp() {
        authService = org.mockito.Mockito.mock(AuthService.class);
        RefreshTokenProperties properties = new RefreshTokenProperties();
        properties.setTtl(Duration.ofDays(7));
        properties.setCookieName("session_token");
        properties.setCookieSecure(true);
        authController = new AuthController(
                authService,
                properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void loginReturnsAccessTokenAndSetsScopedHttpOnlyRefreshCookie() {
        UserResponse user = new UserResponse(1L, "person@example.com", "Person", Role.USER);
        AuthResponse response = new AuthResponse("access-value", "Bearer", 900, user);
        when(authService.login(any(), any(), any()))
                .thenReturn(new AuthResult(response, "refresh-value", NOW.plus(Duration.ofDays(7))));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(HttpHeaders.USER_AGENT, "test-agent");
        request.setRemoteAddr("192.0.2.10");
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthResponse actual = authController.login(
                new LoginRequest("person@example.com", "strong-password"),
                request,
                servletResponse);

        assertEquals(response, actual);
        String cookie = servletResponse.getHeader(HttpHeaders.SET_COOKIE);
        assertNotNull(cookie);
        assertTrue(cookie.startsWith("session_token=refresh-value"));
        assertTrue(cookie.contains("Path=/api/v1/auth"));
        assertTrue(cookie.contains("HttpOnly"));
        assertTrue(cookie.contains("SameSite=Strict"));
        assertTrue(cookie.contains("Secure"));
        verify(authService).login(any(), org.mockito.ArgumentMatchers.eq("test-agent"),
                org.mockito.ArgumentMatchers.eq("192.0.2.10"));
    }

    @Test
    void refreshRotatesCookieAndDoesNotReturnRefreshTokenAsJsonField() {
        UserResponse user = new UserResponse(2L, "person@example.com", "Person", Role.USER);
        AuthResponse response = new AuthResponse("next-access-value", "Bearer", 900, user);
        when(authService.refresh("old-refresh", "test-agent", "192.0.2.11"))
                .thenReturn(new AuthResult(response, "next-refresh", NOW.plus(Duration.ofDays(7))));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new jakarta.servlet.http.Cookie("session_token", "old-refresh"));
        request.addHeader(HttpHeaders.USER_AGENT, "test-agent");
        request.setRemoteAddr("192.0.2.11");
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();

        AuthResponse actual = authController.refresh(request, servletResponse);

        assertEquals(response, actual);
        String cookie = servletResponse.getHeader(HttpHeaders.SET_COOKIE);
        assertTrue(cookie.startsWith("session_token=next-refresh"));
        assertTrue(cookie.contains("Path=/api/v1/auth"));
        assertTrue(cookie.contains("Max-Age=604800"));
        assertTrue(cookie.contains("Secure"));
        assertTrue(cookie.contains("HttpOnly"));
        assertTrue(cookie.contains("SameSite=Strict"));
    }

    @Test
    void logoutAlwaysClearsTheRefreshCookie() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new jakarta.servlet.http.Cookie("session_token", "refresh-value"));
        MockHttpServletResponse response = new MockHttpServletResponse();

        authController.logout(request, response);

        verify(authService).logout("refresh-value");
        assertTrue(response.getHeader(HttpHeaders.SET_COOKIE).contains("Max-Age=0"));
    }

    @Test
    void userSpecificEndpointsRejectRequestsWithoutAuthenticatedPrincipal() {
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> authController.me(null));

        assertEquals(401, exception.getStatusCode().value());
        assertThrows(
                ResponseStatusException.class,
                () -> authController.logoutAll(null, new MockHttpServletResponse()));
    }
}
