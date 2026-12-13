package com.shreyas.url_shortner.auth.token;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "auth.refresh")
public class RefreshTokenProperties {
    private Duration ttl;
    private Duration expiredRetention = Duration.ofDays(7);
    private String cookieName;
    private boolean cookieSecure;

    public Duration getTtl() {
        return ttl;
    }

    public void setTtl(Duration ttl) {
        this.ttl = ttl;
    }

    public Duration getExpiredRetention() {
        return expiredRetention;
    }

    public void setExpiredRetention(Duration expiredRetention) {
        this.expiredRetention = expiredRetention;
    }

    public String getCookieName() {
        return cookieName;
    }

    public void setCookieName(String cookieName) {
        this.cookieName = cookieName;
    }

    public boolean isCookieSecure() {
        return cookieSecure;
    }

    public void setCookieSecure(boolean cookieSecure) {
        this.cookieSecure = cookieSecure;
    }
}
