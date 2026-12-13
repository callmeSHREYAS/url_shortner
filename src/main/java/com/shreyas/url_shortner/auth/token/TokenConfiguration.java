package com.shreyas.url_shortner.auth.token;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({JwtProperties.class, RefreshTokenProperties.class})
public class TokenConfiguration {
    @Bean
    Clock tokenClock() {
        return Clock.systemUTC();
    }
}
