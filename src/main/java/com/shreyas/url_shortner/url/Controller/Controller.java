package com.shreyas.url_shortner.url.Controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;

import com.shreyas.url_shortner.url.URL;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.Service.RedisService;
import com.shreyas.url_shortner.url.Service.UrlService;
import com.shreyas.url_shortner.url.dto.CreateUrlRequest;
import com.shreyas.url_shortner.url.dto.CreateUrlResponse;
import com.shreyas.url_shortner.url.dto.UrlDtoMapper;
import com.shreyas.url_shortner.url.dto.UrlResponse;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/url") // Fixed: Added leading slash for explicit routing
public class Controller {
    private static final int MAX_PAGE_SIZE = 100;

    @Autowired
    private RedisService redisService;

    private final UrlService urlService;
    private final UrlRepository urlRepository;
    private final UrlDtoMapper urlDtoMapper;

    // Constructor Injection
    public Controller(
            UrlService urlService,
            UrlRepository urlRepository,
            UrlDtoMapper urlDtoMapper) {
        this.urlService = urlService;
        this.urlRepository = urlRepository;
        this.urlDtoMapper = urlDtoMapper;
    }

    // POST: Create a short URL
    @PostMapping
    public CreateUrlResponse createURL(@Valid @RequestBody CreateUrlRequest request) {
        // Build the entity here so clients cannot set the id or short code.
        URL url = new URL();
        url.setName(request.getName().trim());
        url.setUrl(request.getUrl().trim());

        String shortCode = urlService.generateShortCode(url.getUrl());
        url.setShortCode(shortCode);
        urlRepository.save(url);
        redisService.save(shortCode, url.getUrl());
        return new CreateUrlResponse(shortCode);
    }

    // GET: Retrieve URLs page by page
    @GetMapping
    @Transactional(readOnly = true)
    public Page<UrlResponse> getAllURl(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {

        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page must be 0 or greater");
        }

        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Size must be between 1 and " + MAX_PAGE_SIZE);
        }

        // Map entities at the controller boundary so persistence fields are not exposed as the API contract.
        return urlRepository.findAll(PageRequest.of(page, size, Sort.by("id").ascending()))
            .map(urlDtoMapper::toResponse);
    }

    // GET: Retrieve specific URL by ID
    @GetMapping("/id/{id}")
    @Transactional(readOnly = true)
    public UrlResponse getUrlByID(@PathVariable Long id) {
        return urlRepository.findById(id)
                .map(urlDtoMapper::toResponse)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "URL not found with id " + id));
    }

    // DELETE: Remove a URL by ID
    @DeleteMapping("/delete/{id}")
    public void deleteUrl(@PathVariable Long id) {
        URL url = urlRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "URL not found with id " + id));
        redisService.delete(url.getShortCode());
        urlRepository.deleteById(id);
    }
}
