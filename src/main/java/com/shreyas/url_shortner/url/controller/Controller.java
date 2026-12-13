package com.shreyas.url_shortner.url.controller;

import org.springframework.data.domain.Page;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import com.shreyas.url_shortner.auth.security.AuthenticatedUser;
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
    public CreateUrlResponse createURL(
            @Valid @RequestBody CreateUrlRequest request,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        return urlManagementService.createUrl(request, authenticatedUser);
    }

    // GET: Retrieve URLs page by page
    @GetMapping
    public Page<UrlResponse> getAllURl(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        return urlManagementService.getAllUrls(authenticatedUser, page, size);
    }

    @GetMapping("/deleted")
    public Page<UrlResponse> getDeletedUrls(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        return urlManagementService.getDeletedUrls(authenticatedUser, page, size);
    }

    // GET: Retrieve specific URL by ID
    @GetMapping("/id/{id}")
    public UrlResponse getUrlByID(
            @PathVariable Long id,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        return urlManagementService.getUrlById(id, authenticatedUser);
    }

    // DELETE: Soft-delete a URL owned by the signed-in account.
    @DeleteMapping("/delete/{id}")
    public void deleteUrl(
            @PathVariable Long id,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        urlManagementService.deleteUrl(id, authenticatedUser);
    }

    @PostMapping("/restore/{id}")
    public void restoreUrl(
            @PathVariable Long id,
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser) {
        urlManagementService.restoreUrl(id, authenticatedUser);
    }
}
