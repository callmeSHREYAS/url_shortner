package com.shreyas.url_shortner.url.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.auth.security.AuthenticatedUser;
import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.user.User;
import com.shreyas.url_shortner.auth.user.UserRepository;
import com.shreyas.url_shortner.url.Url;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.dto.CreateUrlRequest;
import com.shreyas.url_shortner.url.dto.CreateUrlResponse;
import com.shreyas.url_shortner.url.dto.UrlDtoMapper;
import com.shreyas.url_shortner.url.dto.UrlResponse;
import com.shreyas.url_shortner.url.exception.InvalidUrlPaginationException;
import com.shreyas.url_shortner.url.exception.UrlNotFoundException;

@ExtendWith(MockitoExtension.class)
class UrlManagementServiceTest {
    private static final AuthenticatedUser USER = new AuthenticatedUser(7L, Role.USER);
    private static final AuthenticatedUser ADMIN = new AuthenticatedUser(1L, Role.ADMIN);

    @Mock
    private UrlRepository urlRepository;

    @Mock
    private UrlService urlService;

    @Mock
    private RedisService redisService;

    @Mock
    private UrlResolutionCache urlResolutionCache;

    @Mock
    private UrlDtoMapper urlDtoMapper;

    @Mock
    private UserRepository userRepository;
    @Mock
    private RedisInvalidationQueue redisInvalidationQueue;
    @Mock
    private SqlReadinessService sqlReadinessService;

    private UrlManagementService urlManagementService;

    @BeforeEach
    void setUp() {
        urlManagementService = new UrlManagementService(
                urlRepository,
                urlService,
                redisService,
                urlResolutionCache,
                urlDtoMapper,
                userRepository,
                redisInvalidationQueue,
                sqlReadinessService);
    }

    @Test
    void createUrlTrimsValuesAndStoresUrlAndCacheEntry() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName(" Example ");
        request.setUrl(" https://example.com ");
        User owner = new User();
        owner.setId(7L);
        owner.setDisplayName("Sam");
        when(userRepository.findById(7L)).thenReturn(Optional.of(owner));
        when(urlService.generateShortCode("https://example.com")).thenReturn("abc123");
        when(urlRepository.existsByShortCode("abc123")).thenReturn(false);

        CreateUrlResponse response = urlManagementService.createUrl(request, USER);

        assertEquals("abc123", response.shortCode());
        ArgumentCaptor<Url> savedUrl = ArgumentCaptor.forClass(Url.class);
        verify(urlRepository).saveAndFlush(savedUrl.capture());
        assertEquals("Example", savedUrl.getValue().getName());
        assertEquals("https://example.com", savedUrl.getValue().getUrl());
        assertEquals("abc123", savedUrl.getValue().getShortCode());
        assertEquals(owner, savedUrl.getValue().getOwner());
        assertEquals(null, savedUrl.getValue().getDeletedAt());
        verify(redisService).saveUrl("abc123", "https://example.com", null);
        verify(urlResolutionCache).invalidate("abc123");
    }

    @Test
    void createUrlUsesCustomAliasAndExpiry() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName(" Campaign ");
        request.setUrl("https://example.com/campaign");
        request.setCustomAlias("launch2026");
        Instant expiry = Instant.now().plusSeconds(300);
        request.setExpiresAt(expiry);
        User owner = new User();
        owner.setId(7L);
        when(userRepository.findById(7L)).thenReturn(Optional.of(owner));
        when(urlRepository.existsByShortCode("launch2026")).thenReturn(false);

        CreateUrlResponse response = urlManagementService.createUrl(request, USER);

        assertEquals("launch2026", response.shortCode());
        ArgumentCaptor<Url> savedUrl = ArgumentCaptor.forClass(Url.class);
        verify(urlRepository).saveAndFlush(savedUrl.capture());
        assertEquals(expiry, savedUrl.getValue().getExpiresAt());
        verify(redisService).saveUrl("launch2026", "https://example.com/campaign", expiry);
    }

    @Test
    void createUrlRejectsAnAliasAlreadyReservedByAnotherLink() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName("Campaign");
        request.setUrl("https://example.com");
        request.setCustomAlias("launch2026");
        when(userRepository.findById(7L)).thenReturn(Optional.of(user(7L)));
        when(urlRepository.existsByShortCode("launch2026")).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> urlManagementService.createUrl(request, USER));

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(urlRepository, org.mockito.Mockito.never()).saveAndFlush(any(Url.class));
    }

    @Test
    void createUrlRejectsAliasesThatConflictWithApplicationRoutes() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName("Home");
        request.setUrl("https://example.com");
        request.setCustomAlias("Instance");
        when(userRepository.findById(7L)).thenReturn(Optional.of(user(7L)));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> urlManagementService.createUrl(request, USER));

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verifyNoInteractions(urlRepository);
    }

    @Test
    void generatedShortCodeRetriesAfterAConcurrentUniqueCodeConflict() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName("Example");
        request.setUrl("https://example.com");
        when(userRepository.findById(7L)).thenReturn(Optional.of(user(7L)));
        when(urlService.generateShortCode("https://example.com"))
                .thenReturn("reserved1", "available1");
        when(urlRepository.existsByShortCode("reserved1")).thenReturn(false);
        when(urlRepository.existsByShortCode("available1")).thenReturn(false);
        List<String> attemptedCodes = new ArrayList<>();
        doAnswer(invocation -> {
            Url url = invocation.getArgument(0);
            attemptedCodes.add(url.getShortCode());
            if ("reserved1".equals(url.getShortCode())) {
                throw new DataIntegrityViolationException("duplicate short code");
            }
            return null;
        }).when(urlRepository).saveAndFlush(any(Url.class));

        CreateUrlResponse response = urlManagementService.createUrl(request, USER);

        assertEquals("available1", response.shortCode());
        assertEquals(List.of("reserved1", "available1"), attemptedCodes);
        verify(urlRepository, times(2)).saveAndFlush(any(Url.class));
        verify(redisService).saveUrl("available1", "https://example.com", null);
    }

    @Test
    void getAllUrlsRejectsInvalidPageBeforeQueryingRepository() {
        assertThrows(InvalidUrlPaginationException.class,
                () -> urlManagementService.getAllUrls(USER, -1, 50));
        verifyNoInteractions(urlRepository);
    }

    @Test
    void paginationValidationRemainsVisibleWhenSqlIsUnavailable() {
        org.mockito.Mockito.lenient().doThrow(new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Primary SQL is not ready"))
                .when(sqlReadinessService).requireReadyForRequest();

        assertThrows(InvalidUrlPaginationException.class,
                () -> urlManagementService.getAllUrls(USER, -1, 50));
        verifyNoInteractions(urlRepository);
    }

    @Test
    void sqlUnavailableRejectsUrlCreationBeforeRepositoryAccess() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName("Example");
        request.setUrl("https://example.com");
        org.mockito.Mockito.doThrow(new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Primary SQL is not ready"))
                .when(sqlReadinessService).requireReadyForRequest();

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> urlManagementService.createUrl(request, USER));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatusCode());
        verifyNoInteractions(urlRepository, userRepository);
    }

    @Test
    void getAllUrlsRejectsPageSizeAboveLimitBeforeQueryingRepository() {
        assertThrows(InvalidUrlPaginationException.class,
                () -> urlManagementService.getAllUrls(USER, 0, 101));
        verifyNoInteractions(urlRepository);
    }

    @Test
    void getAllUrlsReturnsNewestLinksFirst() {
        when(urlRepository.findAllByOwner_IdAndDeletedAtIsNull(eq(7L), any(Pageable.class)))
                .thenReturn(Page.empty());

        urlManagementService.getAllUrls(USER, 0, 50);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(urlRepository).findAllByOwner_IdAndDeletedAtIsNull(eq(7L), pageable.capture());
        assertEquals(
                Sort.Direction.DESC,
                pageable.getValue().getSort().getOrderFor("createdAt").getDirection());
    }

    @Test
    void deleteUrlMarksOwnedLinkDeletedAndInvalidatesCache() {
        Url url = new Url();
        url.setId(4L);
        url.setShortCode("launch2026");
        when(urlRepository.findByIdAndOwner_Id(4L, 7L)).thenReturn(Optional.of(url));

        urlManagementService.deleteUrl(4L, USER);

        verify(urlRepository).softDeleteById(4L);
        verify(redisInvalidationQueue).queue("launch2026");
        verify(urlResolutionCache).invalidate("launch2026");
        verify(urlRepository, org.mockito.Mockito.never()).deleteById(4L);
    }

    @Test
    void restoreUrlClearsDeletionTimestampAndInvalidatesCache() {
        Url url = new Url();
        url.setShortCode("launch2026");
        url.setDeletedAt(Instant.now());
        when(urlRepository.findByIdAndOwner_IdAndDeletedAtIsNotNull(4L, 7L)).thenReturn(Optional.of(url));

        urlManagementService.restoreUrl(4L, USER);

        verify(urlRepository).save(url);
        assertEquals(null, url.getDeletedAt());
        verify(redisInvalidationQueue).queue("launch2026");
        verify(urlResolutionCache).invalidate("launch2026");
    }

    @Test
    void expiredUrlCannotBeRestored() {
        Url url = new Url();
        url.setShortCode("launch2026");
        url.setDeletedAt(Instant.now());
        url.setExpiresAt(Instant.now().minusSeconds(1));
        when(urlRepository.findByIdAndOwner_IdAndDeletedAtIsNotNull(4L, 7L)).thenReturn(Optional.of(url));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> urlManagementService.restoreUrl(4L, USER));

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
        verify(urlRepository, org.mockito.Mockito.never()).save(any(Url.class));
    }

    @Test
    void userCannotViewAnotherUsersUrlAndGetsNotFound() {
        when(urlRepository.findByIdAndOwner_Id(44L, USER.userId())).thenReturn(Optional.empty());

        assertThrows(UrlNotFoundException.class, () -> urlManagementService.getUrlById(44L, USER));
        verify(urlRepository, org.mockito.Mockito.never()).findById(44L);
    }

    @Test
    void adminCanViewLegacyUrlWithoutAnOwner() {
        Url legacyUrl = new Url();
        legacyUrl.setId(45L);
        when(urlRepository.findById(45L)).thenReturn(Optional.of(legacyUrl));
        when(urlDtoMapper.toResponse(legacyUrl)).thenReturn(
                new UrlResponse(45L, "Legacy", "https://example.com", "legacy1", Instant.now(), null, null));

        urlManagementService.getUrlById(45L, ADMIN);

        verify(urlDtoMapper).toResponse(legacyUrl);
    }

    @Test
    void adminListUsesUnscopedQueryIncludingLegacyOwnedRows() {
        when(urlRepository.findAllByDeletedAtIsNull(any(Pageable.class))).thenReturn(Page.empty());

        urlManagementService.getAllUrls(ADMIN, 0, 50);

        verify(urlRepository).findAllByDeletedAtIsNull(any(Pageable.class));
        verify(urlRepository, org.mockito.Mockito.never())
                .findAllByOwner_IdAndDeletedAtIsNull(any(Long.class), any(Pageable.class));
    }

    @Test
    void adminCanRestoreLegacyDeletedUrlWithoutAnOwner() {
        Url legacyUrl = new Url();
        legacyUrl.setId(46L);
        legacyUrl.setShortCode("legacy1");
        legacyUrl.setDeletedAt(Instant.now());
        when(urlRepository.findByIdAndDeletedAtIsNotNull(46L)).thenReturn(Optional.of(legacyUrl));

        urlManagementService.restoreUrl(46L, ADMIN);

        assertEquals(null, legacyUrl.getDeletedAt());
        verify(urlRepository).save(legacyUrl);
        verify(redisInvalidationQueue).queue("legacy1");
    }

    @Test
    void purgeDeletedUrlsRepeatsFullBatchesUntilFewerThanOneThousandAreDeleted() {
        when(urlRepository.purgeDeletedBeforeRetention(3600)).thenReturn(1000, 1000, 250);

        int purgedCount = urlManagementService.purgeDeletedUrls();

        assertEquals(2250, purgedCount);
        verify(urlRepository, times(3)).purgeDeletedBeforeRetention(3600);
    }

    @Test
    void purgeDeletedUrlsStopsWhenNoRowsAreDeleted() {
        when(urlRepository.purgeDeletedBeforeRetention(3600)).thenReturn(0);

        int purgedCount = urlManagementService.purgeDeletedUrls();

        assertEquals(0, purgedCount);
        verify(urlRepository).purgeDeletedBeforeRetention(3600);
    }

    @Test
    void scheduledPurgeRunsTheDeletedUrlPurge() {
        when(sqlReadinessService.isReady()).thenReturn(true);
        when(urlRepository.purgeDeletedBeforeRetention(3600)).thenReturn(12);

        urlManagementService.purgeDeletedUrlsOnSchedule();

        verify(urlRepository).purgeDeletedBeforeRetention(3600);
    }

    @Test
    void scheduledPurgeWaitsUntilPrimarySqlIsReady() {
        when(sqlReadinessService.isReady()).thenReturn(false);

        urlManagementService.purgeDeletedUrlsOnSchedule();

        verifyNoInteractions(urlRepository);
    }

    @Test
    void uncertainDatabaseWriteIsNotRetried() {
        CreateUrlRequest request = new CreateUrlRequest();
        request.setName("Example");
        request.setUrl("https://example.com");
        when(userRepository.findById(7L)).thenReturn(Optional.of(user(7L)));
        when(urlService.generateShortCode("https://example.com")).thenReturn("abc123");
        when(urlRepository.existsByShortCode("abc123")).thenReturn(false);
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("database timeout"))
                .when(urlRepository).saveAndFlush(any(Url.class));

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> urlManagementService.createUrl(request, USER));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.getStatusCode());
        verify(urlRepository, times(1)).saveAndFlush(any(Url.class));
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        user.setRole(Role.USER);
        return user;
    }
}
