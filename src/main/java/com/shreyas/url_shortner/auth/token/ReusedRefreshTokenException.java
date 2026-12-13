package com.shreyas.url_shortner.auth.token;

public class ReusedRefreshTokenException extends RuntimeException {
    public ReusedRefreshTokenException(String message) {
        super(message);
    }
}
