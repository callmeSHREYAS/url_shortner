package com.shreyas.url_shortner.url.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import com.shreyas.url_shortner.url.Url;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.dto.CreateUrlRequest;
import com.shreyas.url_shortner.url.dto.CreateUrlResponse;
import com.shreyas.url_shortner.url.dto.UrlDtoMapper;
import com.shreyas.url_shortner.url.exception.InvalidUrlPaginationException;

@ExtendWith(MockitoExtension.class)
class UrlManagementServiceTest {
    @Mock
    private UrlRepository urlRepository;

    @Mock
    private UrlService urlService;

    @Mock
    private RedisService redisService;

    @Mock
    private UrlDtoMapper urlDtoMapper;

    private UrlManagementService urlManagementService;

    @BeforeEach
    void setUp() {
        urlManagementService = new UrlManagementService(
                urlRepository,
                urlService,
                redisService,
                urlDtoMapper);
    }

    @Test
    void createUrlTrimsValuesAndStoresUrlAndCacheEntry() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName(" Example ");
        request.setUrl(" https://example.com ");
        when(urlService.generateShortCode("https://example.com")).thenReturn("abc123");

        CreateUrlResponse response = urlManagementService.createUrl(request);

        assertEquals("abc123", response.shortCode());
        ArgumentCaptor<Url> savedUrl = ArgumentCaptor.forClass(Url.class);
        verify(urlRepository).save(savedUrl.capture());
        assertEquals("Example", savedUrl.getValue().getName());
        assertEquals("https://example.com", savedUrl.getValue().getUrl());
        assertEquals("abc123", savedUrl.getValue().getShortCode());
        verify(redisService).save("abc123", "https://example.com");
    }

    @Test
    void getAllUrlsRejectsInvalidPageBeforeQueryingRepository() {
        assertThrows(InvalidUrlPaginationException.class,
                () -> urlManagementService.getAllUrls(-1, 50));
        verifyNoInteractions(urlRepository);
    }

    @Test
    void getAllUrlsRejectsPageSizeAboveLimitBeforeQueryingRepository() {
        assertThrows(InvalidUrlPaginationException.class,
                () -> urlManagementService.getAllUrls(0, 101));
        verifyNoInteractions(urlRepository);
    }

    @Test
    void getAllUrlsReturnsNewestLinksFirst() {
        when(urlRepository.findAll(any(Pageable.class))).thenReturn(Page.empty());

        urlManagementService.getAllUrls(0, 50);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(urlRepository).findAll(pageable.capture());
        assertEquals(Sort.Direction.DESC, pageable.getValue().getSort().getOrderFor("id").getDirection());
    }
}
