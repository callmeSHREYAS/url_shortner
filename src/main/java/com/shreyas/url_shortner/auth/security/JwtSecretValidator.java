package com.shreyas.url_shortner.auth.security;

import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class JwtSecretValidator implements InitializingBean {
    private final String secret;

    public JwtSecretValidator(@Value("${auth.jwt.secret:}") String secret) {
        this.secret = secret;
    }

    @Override
    public void afterPropertiesSet() {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(
                    "JWT_SECRET must be set and contain at least 32 UTF-8 bytes.");
        }
    }
}
