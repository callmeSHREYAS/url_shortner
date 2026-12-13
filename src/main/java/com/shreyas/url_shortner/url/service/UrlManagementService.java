package com.shreyas.url_shortner.url.service;

import java.time.Instant;
import java.util.Locale;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.account.UserAccount;
import com.shreyas.url_shortner.account.UserAccountRepository;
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
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> RESERVED_ALIASES = Set.of("instance", "zookeeper");

    private final UrlRepository urlRepository;
    private final UrlService urlService;
    private final RedisService redisService;
    private final UrlDtoMapper urlDtoMapper;
    private final UserAccountRepository accountRepository;

    public UrlManagementService(
            UrlRepository urlRepository,
            UrlService urlService,
            RedisService redisService,
            UrlDtoMapper urlDtoMapper,
            UserAccountRepository accountRepository) {
        this.urlRepository = urlRepository;
        this.urlService = urlService;
        this.redisService = redisService;
        this.urlDtoMapper = urlDtoMapper;
        this.accountRepository = accountRepository;
    }

    public CreateUrlResponse createUrl(CreateUrlRequest request, Long ownerId) {
        UserAccount owner = accountRepository.findById(ownerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in"));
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
        return new CreateUrlResponse(shortCode);
    }

    @Transactional(readOnly = true)
    public Page<UrlResponse> getAllUrls(Long ownerId, int page, int size) {
        validatePagination(page, size);
        return urlRepository.findAllByOwner_IdAndActiveTrue(ownerId, pageRequest(page, size))
                .map(urlDtoMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public Page<UrlResponse> getDeletedUrls(Long ownerId, int page, int size) {
        validatePagination(page, size);
        return urlRepository.findAllByOwner_IdAndActiveFalse(ownerId, pageRequest(page, size))
                .map(urlDtoMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public UrlResponse getUrlById(Long id, Long ownerId) {
        return urlRepository.findByIdAndOwner_Id(id, ownerId)
                .map(urlDtoMapper::toResponse)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
    }

    public void deleteUrl(Long id, Long ownerId) {
        Url url = urlRepository.findByIdAndOwner_Id(id, ownerId)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
        url.setActive(false);
        urlRepository.save(url);
        redisService.delete(url.getShortCode());
    }

    public void restoreUrl(Long id, Long ownerId) {
        Url url = urlRepository.findByIdAndOwner_IdAndActiveFalse(id, ownerId)
                .orElseThrow(() -> new UrlNotFoundException("Deleted URL not found with id " + id));
        if (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An expired link cannot be restored");
        }

        url.setActive(true);
        urlRepository.save(url);
        redisService.delete(url.getShortCode());
    }

    private String saveWithGeneratedCode(Url url) {
        for (int attempt = 0; attempt < 10; attempt++) {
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
