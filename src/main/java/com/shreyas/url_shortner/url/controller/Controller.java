package com.shreyas.url_shortner.url.controller;

import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.*;

import com.shreyas.url_shortner.url.service.UrlManagementService;
import com.shreyas.url_shortner.url.dto.CreateUrlRequest;
import com.shreyas.url_shortner.url.dto.CreateUrlResponse;
import com.shreyas.url_shortner.url.dto.UrlResponse;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/url") // Fixed: Added leading slash for explicit routing
public class Controller {
    private final UrlManagementService urlManagementService;

    public Controller(UrlManagementService urlManagementService) {
        this.urlManagementService = urlManagementService;
    }

    // POST: Create a short URL
    @PostMapping
    public CreateUrlResponse createURL(@Valid @RequestBody CreateUrlRequest request) {
        return urlManagementService.createUrl(request);
    }

    // GET: Retrieve URLs page by page
    @GetMapping
    public Page<UrlResponse> getAllURl(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return urlManagementService.getAllUrls(page, size);
    }

    // GET: Retrieve specific URL by ID
    @GetMapping("/id/{id}")
    public UrlResponse getUrlByID(@PathVariable Long id) {
        return urlManagementService.getUrlById(id);
    }

    // DELETE: Remove a URL by ID
    @DeleteMapping("/delete/{id}")
    public void deleteUrl(@PathVariable Long id) {
        urlManagementService.deleteUrl(id);
    }
}
