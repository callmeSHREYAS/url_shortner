package com.shreyas.url_shortner.url.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;

import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.url.Url;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.service.RedisService;
import com.shreyas.url_shortner.url.service.RedisFallbackGuard;
import com.shreyas.url_shortner.url.service.UrlResolutionCache;

@ExtendWith(MockitoExtension.class)
class RedirectControllerTest {
    @Mock
    private UrlRepository urlRepository;

    @Mock
    private RedisService redisService;
    @Mock
    private SqlReadinessService sqlReadinessService;

    private RedirectController controller;

    @BeforeEach
    void setUp() {
        controller = new RedirectController(urlRepository, redisService, new UrlResolutionCache(),
                new RedisFallbackGuard(), sqlReadinessService);
        lenient().doNothing().when(sqlReadinessService).requireReadyForRequest();
    }

    @Test
    void redirectsAndCachesAnActiveUnexpiredLink() {
        Url url = new Url();
        url.setUrl("https://example.com");
        Instant expiresAt = Instant.now().plusSeconds(120);
        url.setExpiresAt(expiresAt);
        when(redisService.getResult("Alias7")).thenReturn(RedisService.RedisReadResult.miss());
        when(urlRepository.findByShortCodeAndDeletedAtIsNull("Alias7")).thenReturn(Optional.of(url));

        RedirectView redirect = controller.redirect("Alias7");

        assertEquals("https://example.com", redirect.getUrl());
        verify(redisService).saveUrl("Alias7", "https://example.com", expiresAt);
    }

    @Test
    void expiredLinksStopRedirectingAndAreNegativeCached() {
        Url url = new Url();
        url.setUrl("https://example.com");
        url.setExpiresAt(Instant.now().minusSeconds(1));
        when(redisService.getResult("expired1")).thenReturn(RedisService.RedisReadResult.miss());
        when(urlRepository.findByShortCodeAndDeletedAtIsNull("expired1")).thenReturn(Optional.of(url));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> controller.redirect("expired1"));

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verify(redisService).cacheNotFound("expired1");
    }

    @Test
    void deletedLinksCannotRedirect() {
        when(redisService.getResult("deleted1")).thenReturn(RedisService.RedisReadResult.miss());
        when(urlRepository.findByShortCodeAndDeletedAtIsNull("deleted1")).thenReturn(Optional.empty());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> controller.redirect("deleted1"));

        assertEquals(HttpStatus.NOT_FOUND, exception.getStatusCode());
        verify(redisService).cacheNotFound("deleted1");
    }

    @Test
    void sqlUnavailableAfterRedisMissReturnsServiceUnavailableInsteadOfNotFound() {
        org.mockito.Mockito.doThrow(new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Primary SQL is not ready"))
                .when(sqlReadinessService).requireReadyForRequest();
        when(redisService.getResult("unknown1")).thenReturn(RedisService.RedisReadResult.miss());

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> controller.redirect("unknown1"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatusCode());
        verifyNoInteractions(urlRepository);
    }

    @Test
    void cachesHotUrlLocallyWithoutRepeatedRedisOrDatabaseCalls() {
        when(redisService.getResult("cached1")).thenReturn(
                RedisService.RedisReadResult.hit("https://example.com/cached"));

        RedirectView firstRedirect = controller.redirect("cached1");
        RedirectView secondRedirect = controller.redirect("cached1");

        assertEquals("https://example.com/cached", firstRedirect.getUrl());
        assertEquals("https://example.com/cached", secondRedirect.getUrl());
        verify(redisService).getResult("cached1");
        verifyNoInteractions(urlRepository);
    }
}
