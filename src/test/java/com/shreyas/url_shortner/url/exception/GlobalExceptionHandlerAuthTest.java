package com.shreyas.url_shortner.url.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.shreyas.url_shortner.auth.exception.EmailAlreadyRegisteredException;
import com.shreyas.url_shortner.auth.exception.InvalidCredentialsException;
import com.shreyas.url_shortner.auth.token.ReusedRefreshTokenException;

class GlobalExceptionHandlerAuthTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void loginFailureUsesStandardJsonAndGenericMessage() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleInvalidCredentials(new InvalidCredentialsException());

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(401, response.getBody().get("status"));
        assertEquals("Unauthorized", response.getBody().get("error"));
        assertEquals("Invalid email or password", response.getBody().get("message"));
        assertNotNull(response.getBody().get("timestamp"));
    }

    @Test
    void refreshTokenReuseReturnsStandardUnauthorizedJson() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleInvalidRefreshToken(new ReusedRefreshTokenException("internal reuse detail"));

        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("Invalid or expired refresh token", response.getBody().get("message"));
        assertNotNull(response.getBody().get("timestamp"));
    }

    @Test
    void duplicateEmailReturnsStandardConflictJson() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleEmailAlreadyRegistered(new EmailAlreadyRegisteredException());

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals("An account with this email already exists", response.getBody().get("message"));
        assertNotNull(response.getBody().get("timestamp"));
    }
}
