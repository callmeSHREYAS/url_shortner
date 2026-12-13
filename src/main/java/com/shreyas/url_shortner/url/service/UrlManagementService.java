package com.shreyas.url_shortner.url.service;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    private final UrlRepository urlRepository;
    private final UrlService urlService;
    private final RedisService redisService;
    private final UrlDtoMapper urlDtoMapper;

    public UrlManagementService(
            UrlRepository urlRepository,
            UrlService urlService,
            RedisService redisService,
            UrlDtoMapper urlDtoMapper) {
        this.urlRepository = urlRepository;
        this.urlService = urlService;
        this.redisService = redisService;
        this.urlDtoMapper = urlDtoMapper;
    }

    public CreateUrlResponse createUrl(CreateUrlRequest request) {
        Url url = new Url();
        url.setName(request.getName().trim());
        url.setUrl(request.getUrl().trim());

        String shortCode = urlService.generateShortCode(url.getUrl());
        url.setShortCode(shortCode);
        urlRepository.save(url);
        redisService.save(shortCode, url.getUrl());
        return new CreateUrlResponse(shortCode);
    }

    @Transactional(readOnly = true)
    public Page<UrlResponse> getAllUrls(int page, int size) {
        if (page < 0) {
            throw new InvalidUrlPaginationException("Page must be 0 or greater");
        }

        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidUrlPaginationException("Size must be between 1 and " + MAX_PAGE_SIZE);
        }

        return urlRepository.findAll(PageRequest.of(page, size, Sort.by("id").descending()))
                .map(urlDtoMapper::toResponse);
    }

    @Transactional(readOnly = true)
    public UrlResponse getUrlById(Long id) {
        return urlRepository.findById(id)
                .map(urlDtoMapper::toResponse)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
    }

    public void deleteUrl(Long id) {
        Url url = urlRepository.findById(id)
                .orElseThrow(() -> new UrlNotFoundException("URL not found with id " + id));
        redisService.delete(url.getShortCode());
        urlRepository.deleteById(id);
    }
}
