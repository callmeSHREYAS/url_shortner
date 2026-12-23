package com.shreyas.url_shortner.url.service;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.auth.security.AuthenticatedUser;
import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.ha.RequestDeadline;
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

@Service
public class UrlManagementService {
    private static final Logger logger = LoggerFactory.getLogger(UrlManagementService.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final int DELETE_PURGE_BATCH_SIZE = 1000;
    private static final int DELETED_URL_RETENTION_SECONDS = 60 * 60;
    private static final Set<String> RESERVED_ALIASES = Set.of("instance", "zookeeper");

    private final UrlRepository urlRepository;
    private final UrlService urlService;
    private final RedisService redisService;
    private final UrlResolutionCache urlResolutionCache;
    private final UrlDtoMapper urlDtoMapper;
    private final UserRepository userRepository;
    private final RedisInvalidationQueue redisInvalidationQueue;
    private final SqlReadinessService sqlReadinessService;

    public UrlManagementService(
            UrlRepository urlRepository,
            UrlService urlService,
            RedisService redisService,
            UrlResolutionCache urlResolutionCache,
            UrlDtoMapper urlDtoMapper,
            UserRepository userRepository,
            RedisInvalidationQueue redisInvalidationQueue,
            SqlReadinessService sqlReadinessService) {
        this.urlRepository = urlRepository;
        this.urlService = urlService;
        this.redisService = redisService;
        this.urlResolutionCache = urlResolutionCache;
        this.urlDtoMapper = urlDtoMapper;
        this.userRepository = userRepository;
        this.redisInvalidationQueue = redisInvalidationQueue;
        this.sqlReadinessService = sqlReadinessService;
    }

    public CreateUrlResponse createUrl(CreateUrlRequest request, AuthenticatedUser authenticatedUser) {
        sqlReadinessService.requireReadyForRequest();
        Long ownerId = requireUserId(authenticatedUser);
        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required"));
        Url url = new Url();
        url.setName(request.getName().trim());
        url.setUrl(request.getUrl().trim());
        url.setOwner(owner);
        url.setExpiresAt(request.getExpiresAt());

        String shortCode = request.getCustomAlias();
        if (shortCode != null && !shortCode.isBlank()) {
            if (RESERVED_ALIASES.contains(shortCode.toLowerCase(Locale.ROOT))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That custom alias is reserved by the application");
            }
            if (urlRepository.existsByShortCode(shortCode)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That custom alias is already in use");
            }
            url.setShortCode(shortCode);
            saveUrl(url, true);
        } else {
            shortCode = saveWithGeneratedCode(url);
        }
        redisService.saveUrl(shortCode, url.getUrl(), url.getExpiresAt());
        urlResolutionCache.invalidate(shortCode);
        return new CreateUrlResponse(shortCode);
    }

    @Transactional(readOnly = true)
    public Page<UrlResponse> getAllUrls(AuthenticatedUser authenticatedUser, int page, int size) {
        validatePagination(page, size);
        sqlReadinessService.requireReadyForRequest();
        if (isAdmin(authenticatedUser)) {
            return urlRepository.findAllByDeletedAtIsNull(pageRequest(page, size))
                    .map(urlDtoMapper::toResponse);
        }
        Long ownerId = requireUserId(authenticatedUser);
        return urlRepository.findAllByOwner_IdAndDeletedAtIsNull(ownerId, pageRequest(page, size))
                .map(urlDtoMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<UrlResponse> getDeletedUrls(AuthenticatedUser authenticatedUser, int page, int size) {
        validatePagination(page, size);
        sqlReadinessService.requireReadyForRequest();
        if (isAdmin(authenticatedUser)) {
            return urlRepository.findAllByDeletedAtIsNotNull(pageRequest(page, size))
                    .map(urlDtoMapper::toResponse);
        }
        Long ownerId = requireUserId(authenticatedUser);
        return urlRepository.findAllByOwner_IdAndDeletedAtIsNotNull(ownerId, pageRequest(page, size))
                .map(urlDtoMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public UrlResponse getUrlById(Long id, AuthenticatedUser authenticatedUser) {
        sqlReadinessService.requireReadyForRequest();
        return findAccessibleUrl(id, authenticatedUser)
                .map(urlDtoMapper::toResponse)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
    }

    @Transactional
    public void deleteUrl(Long id, AuthenticatedUser authenticatedUser) {
        sqlReadinessService.requireReadyForRequest();
        Url url = findAccessibleUrl(id, authenticatedUser)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
        // Database authority: soft-delete succeeds first, then Redis invalidation is retried.
        urlRepository.softDeleteById(url.getId());
        redisInvalidationQueue.queue(url.getShortCode());
        urlResolutionCache.invalidate(url.getShortCode());
    }

    public void restoreUrl(Long id, AuthenticatedUser authenticatedUser) {
        sqlReadinessService.requireReadyForRequest();
        Optional<Url> deletedUrl;
        if (isAdmin(authenticatedUser)) {
            deletedUrl = urlRepository.findByIdAndDeletedAtIsNotNull(id);
        } else {
            deletedUrl = urlRepository.findByIdAndOwner_IdAndDeletedAtIsNotNull(
                    id,
                    requireUserId(authenticatedUser));
        }
        Url url = deletedUrl
                .orElseThrow(() -> new UrlNotFoundException("Deleted URL not found with id " + id));
        if (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An expired link cannot be restored");
        }

        url.setDeletedAt(null);
        // Restore only persists in MySQL after validation; Redis is populated on a later lookup.
        urlRepository.save(url);
        redisInvalidationQueue.queue(url.getShortCode());
        urlResolutionCache.invalidate(url.getShortCode());
    }

    public int purgeDeletedUrls() {
        sqlReadinessService.requireReadyForRequest();
        int totalDeleted = 0;
        int deletedInBatch;
        do {
            deletedInBatch = urlRepository.purgeDeletedBeforeRetention(DELETED_URL_RETENTION_SECONDS);
            totalDeleted += deletedInBatch;
        } while (deletedInBatch == DELETE_PURGE_BATCH_SIZE);
        return totalDeleted;
    }
    
    @Scheduled(fixedDelay = 60_000)
    public void purgeDeletedUrlsOnSchedule() {
        if (!sqlReadinessService.isReady()) {
            return;
        }
        int purgedCount = purgeDeletedUrls();
        if (purgedCount > 0) {
            logger.info("Purged {} deleted URLs past their retention period.", purgedCount);
        }
    }

    private Optional<Url> findAccessibleUrl(Long id, AuthenticatedUser authenticatedUser) {
        if (isAdmin(authenticatedUser)) {
            return urlRepository.findById(id);
        }
        return urlRepository.findByIdAndOwner_Id(id, requireUserId(authenticatedUser));
    }

    private boolean isAdmin(AuthenticatedUser authenticatedUser) {
        return authenticatedUser != null && authenticatedUser.role() == Role.ADMIN;
    }

    private Long requireUserId(AuthenticatedUser authenticatedUser) {
        if (authenticatedUser == null || authenticatedUser.userId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return authenticatedUser.userId();
    }

    private String saveWithGeneratedCode(Url url) {
        for (int attempt = 0; attempt < 10; attempt++) {
            if (RequestDeadline.remainingMillis() < 100) {
                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE, "Request deadline exceeded before URL creation completed");
            }
            String shortCode = urlService.generateShortCode(url.getUrl());
            if (!urlRepository.existsByShortCode(shortCode)) {
                url.setShortCode(shortCode);
                try {
                    saveUrl(url, false);
                    return shortCode;
                } catch (DataIntegrityViolationException e) {
                    // A concurrent insert may reserve the code after the existence check.
                }
            }
        }
        throw new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "Could not allocate a unique short code. Please try again.");
    }

    private void saveUrl(Url url, boolean customAlias) {
        try {
            urlRepository.saveAndFlush(url);
        } catch (DataIntegrityViolationException e) {
            if (customAlias) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That custom alias is already in use", e);
            }
            throw e;
        } catch (DataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Database unavailable; URL mapping may require reconciliation", exception);
        }
    }

    private PageRequest pageRequest(int page, int size) {
        return PageRequest.of(
                page,
                size,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
    }

    private void validatePagination(int page, int size) {
        if (page < 0) {
            throw new InvalidUrlPaginationException("Page must be 0 or greater");
        }

        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidUrlPaginationException("Size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }
}
