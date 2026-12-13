package com.shreyas.url_shortner.auth;

import java.time.Clock;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shreyas.url_shortner.auth.exception.EmailAlreadyRegisteredException;
import com.shreyas.url_shortner.auth.exception.AuthenticationRequiredException;
import com.shreyas.url_shortner.auth.exception.InvalidCredentialsException;
import com.shreyas.url_shortner.auth.token.IssuedRefreshToken;
import com.shreyas.url_shortner.auth.token.InvalidRefreshTokenException;
import com.shreyas.url_shortner.auth.token.JwtProperties;
import com.shreyas.url_shortner.auth.token.JwtService;
import com.shreyas.url_shortner.auth.token.RefreshTokenService;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.user.User;
import com.shreyas.url_shortner.auth.user.UserService;
import com.shreyas.url_shortner.auth.web.dto.AuthResponse;
import com.shreyas.url_shortner.auth.web.dto.LoginRequest;
import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;
import com.shreyas.url_shortner.auth.web.dto.UserResponse;

@Service
public class AuthService {
    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final RefreshTokenService refreshTokenService;
    private final Clock clock;

    public AuthService(
            UserService userService,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            JwtProperties jwtProperties,
            RefreshTokenService refreshTokenService,
            Clock tokenClock) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.refreshTokenService = refreshTokenService;
        this.clock = tokenClock;
    }

    @Transactional
    public UserResponse register(RegisterRequest request) {
        // Encode the password once before persistence; response mapping never exposes the stored hash.
        if (userService.existsByEmail(request.email())) {
            throw new EmailAlreadyRegisteredException();
        }

        User user = new User();
        user.setEmail(request.email());
        user.setDisplayName(request.displayName().trim());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setRole(Role.USER);
        user.setEnabled(true);

        try {
            return toUserResponse(userService.save(user));
        } catch (DataIntegrityViolationException exception) {
            throw new EmailAlreadyRegisteredException(exception);
        }
    }

    @Transactional
    public AuthResult login(LoginRequest request, String userAgent, String ipAddress) {
        User user = userService.findByEmail(request.email())
                .orElseThrow(InvalidCredentialsException::new);

        // Keep unknown emails, disabled accounts, and wrong passwords indistinguishable to callers.
        if (!user.isEnabled() || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        user.setLastLoginAt(clock.instant());
        user = userService.save(user);
        // Each successful login begins an independent family so sessions can be revoked separately.
        IssuedRefreshToken refreshToken = refreshTokenService.issue(user, userAgent, ipAddress);
        return createAuthResult(user, refreshToken);
    }

    public AuthResult refresh(String refreshToken, String userAgent, String ipAddress) {
        // Rotation consumes the old token in RefreshTokenService before returning its replacement.
        IssuedRefreshToken rotated = refreshTokenService.rotate(refreshToken, userAgent, ipAddress);
        User user = rotated.user();
        if (!user.isEnabled()) {
            refreshTokenService.revokeFamily(rotated.familyId());
            throw new InvalidRefreshTokenException("Invalid refresh token");
        }
        return createAuthResult(user, rotated);
    }

    public void logout(String refreshToken) {
        refreshTokenService.revoke(refreshToken);
    }

    public void logoutAll(Long userId) {
        refreshTokenService.revokeAllForUser(userId);
    }

    @Transactional(readOnly = true)
    public UserResponse getUser(Long userId) {
        return userService.findById(userId)
                .map(this::toUserResponse)
                .orElseThrow(AuthenticationRequiredException::new);
    }

    private AuthResult createAuthResult(User user, IssuedRefreshToken refreshToken) {
        AuthResponse response = new AuthResponse(
                jwtService.createAccessToken(user),
                "Bearer",
                jwtProperties.getAccessTokenTtl().toSeconds(),
                toUserResponse(user));
        return new AuthResult(response, refreshToken.token(), refreshToken.expiresAt());
    }

    private UserResponse toUserResponse(User user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getDisplayName(), user.getRole());
    }
}
