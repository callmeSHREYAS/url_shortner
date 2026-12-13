package com.shreyas.url_shortner.auth.web;

import java.time.Duration;
import java.time.Clock;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.auth.AuthResult;
import com.shreyas.url_shortner.auth.AuthService;
import com.shreyas.url_shortner.auth.security.AuthenticatedUser;
import com.shreyas.url_shortner.auth.token.ExpiredRefreshTokenException;
import com.shreyas.url_shortner.auth.token.InvalidRefreshTokenException;
import com.shreyas.url_shortner.auth.token.RefreshTokenProperties;
import com.shreyas.url_shortner.auth.token.ReusedRefreshTokenException;
import com.shreyas.url_shortner.auth.web.dto.AuthResponse;
import com.shreyas.url_shortner.auth.web.dto.LoginRequest;
import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;
import com.shreyas.url_shortner.auth.web.dto.UserResponse;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String REFRESH_COOKIE_PATH = "/api/v1/auth";

    private final AuthService authService;
    private final RefreshTokenProperties refreshTokenProperties;
    private final Clock clock;

    public AuthController(
            AuthService authService,
            RefreshTokenProperties refreshTokenProperties,
            Clock tokenClock) {
        this.authService = authService;
        this.refreshTokenProperties = refreshTokenProperties;
        this.clock = tokenClock;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    @PostMapping("/login")
    public AuthResponse login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        AuthResult result = authService.login(
                request,
                servletRequest.getHeader(HttpHeaders.USER_AGENT),
                servletRequest.getRemoteAddr());
        writeRefreshCookie(servletResponse, result.refreshToken(), refreshTokenProperties.getTtl());
        return result.response();
    }

    @PostMapping("/refresh")
    public AuthResponse refresh(HttpServletRequest request, HttpServletResponse response) {
        try {
            AuthResult result = authService.refresh(
                    readRefreshCookie(request),
                    request.getHeader(HttpHeaders.USER_AGENT),
                    request.getRemoteAddr());
            writeRefreshCookie(
                    response,
                    result.refreshToken(),
                    Duration.between(clock.instant(), result.refreshTokenExpiresAt()));
            return result.response();
        } catch (InvalidRefreshTokenException | ExpiredRefreshTokenException | ReusedRefreshTokenException exception) {
            // Drop rejected or replayed credentials from the browser, then preserve the 401 error path.
            clearRefreshCookie(response);
            throw exception;
        }
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request, HttpServletResponse response) {
        authService.logout(readRefreshCookie(request));
        clearRefreshCookie(response);
    }

    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logoutAll(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            HttpServletResponse response) {
        authService.logoutAll(requireUserId(authenticatedUser));
        clearRefreshCookie(response);
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        return authService.getUser(requireUserId(authenticatedUser));
    }

    private Long requireUserId(AuthenticatedUser authenticatedUser) {
        if (authenticatedUser == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return authenticatedUser.userId();
    }

    private String readRefreshCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (refreshTokenProperties.getCookieName().equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private void writeRefreshCookie(HttpServletResponse response, String value, Duration maxAge) {
        // The opaque refresh credential stays out of JSON and is sent only in a scoped HttpOnly cookie.
        ResponseCookie cookie = ResponseCookie.from(refreshTokenProperties.getCookieName(), value)
                .httpOnly(true)
                .secure(refreshTokenProperties.isCookieSecure())
                .sameSite("Strict")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(maxAge)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(refreshTokenProperties.getCookieName(), "")
                .httpOnly(true)
                .secure(refreshTokenProperties.isCookieSecure())
                .sameSite("Strict")
                .path(REFRESH_COOKIE_PATH)
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
