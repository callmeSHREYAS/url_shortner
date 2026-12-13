package com.shreyas.url_shortner.account;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.shreyas.url_shortner.account.dto.AccountResponse;
import com.shreyas.url_shortner.account.dto.SignInRequest;
import com.shreyas.url_shortner.account.dto.SignUpRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/auth")
public class AccountController {
    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse signUp(@Valid @RequestBody SignUpRequest request) {
        return accountService.signUp(request);
    }

    @PostMapping("/signin")
    public AccountResponse signIn(@Valid @RequestBody SignInRequest request) {
        return accountService.signIn(request);
    }
}
