package com.shreyas.url_shortner.url.controller;

import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletRequest;

import com.shreyas.url_shortner.account.AccountSession;
import com.shreyas.url_shortner.url.service.UrlManagementService;
import com.shreyas.url_shortner.url.dto.CreateUrlRequest;
import com.shreyas.url_shortner.url.dto.CreateUrlResponse;
import com.shreyas.url_shortner.url.dto.UrlResponse;

import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/url") // Fixed: Added leading slash for explicit routing
public class Controller {
    private final UrlManagementService urlManagementService;
    private final AccountSession accountSession;

    public Controller(UrlManagementService urlManagementService, AccountSession accountSession) {
        this.urlManagementService = urlManagementService;
        this.accountSession = accountSession;
    }

    // POST: Create a short URL
    @PostMapping
    public CreateUrlResponse createURL(
            @Valid @RequestBody CreateUrlRequest request,
            HttpServletRequest servletRequest) {
        return urlManagementService.createUrl(request, accountSession.requireAccountId(servletRequest));
    }

    // GET: Retrieve URLs page by page
    @GetMapping
    public Page<UrlResponse> getAllURl(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            HttpServletRequest servletRequest) {
        return urlManagementService.getAllUrls(
                accountSession.requireAccountId(servletRequest),
                page,
                size);
    }

    @GetMapping("/deleted")
    public Page<UrlResponse> getDeletedUrls(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size,
            HttpServletRequest servletRequest) {
        return urlManagementService.getDeletedUrls(
                accountSession.requireAccountId(servletRequest),
                page,
                size);
    }

    // GET: Retrieve specific URL by ID
    @GetMapping("/id/{id}")
    public UrlResponse getUrlByID(@PathVariable Long id, HttpServletRequest servletRequest) {
        return urlManagementService.getUrlById(id, accountSession.requireAccountId(servletRequest));
    }

    // DELETE: Soft-delete a URL owned by the signed-in account.
    @DeleteMapping("/delete/{id}")
    public void deleteUrl(@PathVariable Long id, HttpServletRequest servletRequest) {
        urlManagementService.deleteUrl(id, accountSession.requireAccountId(servletRequest));
    }

    @PostMapping("/restore/{id}")
    public void restoreUrl(@PathVariable Long id, HttpServletRequest servletRequest) {
        urlManagementService.restoreUrl(id, accountSession.requireAccountId(servletRequest));
    }
}
