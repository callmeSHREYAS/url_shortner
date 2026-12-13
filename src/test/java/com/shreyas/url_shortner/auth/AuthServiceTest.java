package com.shreyas.url_shortner.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Arrays;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.shreyas.url_shortner.auth.exception.EmailAlreadyRegisteredException;
import com.shreyas.url_shortner.auth.exception.InvalidCredentialsException;
import com.shreyas.url_shortner.auth.token.IssuedRefreshToken;
import com.shreyas.url_shortner.auth.token.JwtProperties;
import com.shreyas.url_shortner.auth.token.JwtService;
import com.shreyas.url_shortner.auth.token.RefreshTokenService;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.user.User;
import com.shreyas.url_shortner.auth.user.UserService;
import com.shreyas.url_shortner.auth.web.dto.LoginRequest;
import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    @Mock
    private UserService userService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtService jwtService;

    @Mock
    private RefreshTokenService refreshTokenService;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        JwtProperties jwtProperties = new JwtProperties();
        jwtProperties.setAccessTokenTtl(Duration.ofMinutes(15));
        authService = new AuthService(
                userService,
                passwordEncoder,
                jwtService,
                jwtProperties,
                refreshTokenService,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void registerStoresBcryptHashAndReturnsOnlyPublicUserFields() {
        when(userService.existsByEmail("person@example.com")).thenReturn(false);
        when(passwordEncoder.encode("strong-password")).thenReturn("$2b$12$test-hash");
        when(userService.save(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            user.setId(7L);
            user.setEmail("person@example.com");
            return user;
        });

        var response = authService.register(
                new RegisterRequest("person@example.com", " Person ", "strong-password"));

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userService).save(userCaptor.capture());
        assertEquals("$2b$12$test-hash", userCaptor.getValue().getPasswordHash());
        assertEquals("Person", userCaptor.getValue().getDisplayName());
        assertEquals("person@example.com", response.email());
        assertFalse(Arrays.stream(response.getClass().getRecordComponents())
                .anyMatch(component -> component.getName().equals("passwordHash")));
        assertFalse(response.toString().contains("$2b$"));
    }

    @Test
    void registerRejectsAnExistingNormalizedEmail() {
        when(userService.existsByEmail(" PERSON@example.com ")).thenReturn(true);

        assertThrows(
                EmailAlreadyRegisteredException.class,
                () -> authService.register(
                        new RegisterRequest(" PERSON@example.com ", "Person", "strong-password")));
    }

    @Test
    void loginUsesTheSameFailureForUnknownEmailAndWrongPassword() {
        when(userService.findByEmail("unknown@example.com")).thenReturn(Optional.empty());
        InvalidCredentialsException unknownEmailFailure = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(
                        new LoginRequest("unknown@example.com", "strong-password"),
                        "test-agent",
                        "192.0.2.1"));

        User user = user(8L);
        user.setPasswordHash("$2b$12$stored-hash");
        when(userService.findByEmail("known@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("wrong-password", "$2b$12$stored-hash")).thenReturn(false);
        InvalidCredentialsException wrongPasswordFailure = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(
                        new LoginRequest("known@example.com", "wrong-password"),
                        "test-agent",
                        "192.0.2.1"));

        assertEquals("Invalid email or password", unknownEmailFailure.getMessage());
        assertEquals(unknownEmailFailure.getMessage(), wrongPasswordFailure.getMessage());
    }

    @Test
    void successfulLoginIssuesJwtAndRefreshTokenAndRecordsLoginTime() {
        User user = user(9L);
        user.setPasswordHash("$2b$12$stored-hash");
        when(userService.findByEmail("person@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("strong-password", "$2b$12$stored-hash")).thenReturn(true);
        when(userService.save(user)).thenReturn(user);
        when(jwtService.createAccessToken(user)).thenReturn("access-token");
        when(refreshTokenService.issue(user, "test-agent", "192.0.2.2"))
                .thenReturn(new IssuedRefreshToken("opaque-refresh", user, "family-1", NOW.plus(Duration.ofDays(7))));

        AuthResult result = authService.login(
                new LoginRequest("person@example.com", "strong-password"),
                "test-agent",
                "192.0.2.2");

        assertEquals("access-token", result.response().accessToken());
        assertEquals("Bearer", result.response().tokenType());
        assertEquals(900, result.response().expiresInSeconds());
        assertEquals("opaque-refresh", result.refreshToken());
        assertEquals(NOW, user.getLastLoginAt());
        assertEquals(Role.USER, result.response().user().role());
        verify(refreshTokenService).issue(user, "test-agent", "192.0.2.2");
    }

    @Test
    void disabledUserCannotLogIn() {
        User user = user(10L);
        user.setEnabled(false);
        when(userService.findByEmail("disabled@example.com")).thenReturn(Optional.of(user));

        InvalidCredentialsException exception = assertThrows(
                InvalidCredentialsException.class,
                () -> authService.login(
                        new LoginRequest("disabled@example.com", "strong-password"),
                        "test-agent",
                        "192.0.2.3"));

        assertEquals("Invalid email or password", exception.getMessage());
        assertTrue(user.getLastLoginAt() == null);
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        user.setEmail("person@example.com");
        user.setDisplayName("Person");
        user.setRole(Role.USER);
        user.setEnabled(true);
        return user;
    }
}
