package com.shreyas.url_shortner.account;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import com.shreyas.url_shortner.account.dto.AccountResponse;
import com.shreyas.url_shortner.account.dto.SignInRequest;
import com.shreyas.url_shortner.account.dto.SignUpRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/auth")
public class AccountController {
    public static final String ACCOUNT_ID_ATTRIBUTE = "accountId";

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse signUp(@Valid @RequestBody SignUpRequest request, HttpServletRequest servletRequest) {
        AccountResponse account = accountService.signUp(request);
        startSession(servletRequest, account.id());
        return account;
    }

    @PostMapping("/signin")
    public AccountResponse signIn(@Valid @RequestBody SignInRequest request, HttpServletRequest servletRequest) {
        AccountResponse account = accountService.signIn(request);
        startSession(servletRequest, account.id());
        return account;
    }

    @GetMapping("/session")
    public AccountResponse session(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !(session.getAttribute(ACCOUNT_ID_ATTRIBUTE) instanceof Long accountId)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in");
        }
        return accountService.getAccount(accountId);
    }

    @PostMapping("/signout")
    public void signOut(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    private void startSession(HttpServletRequest request, Long accountId) {
        HttpSession existingSession = request.getSession(false);
        if (existingSession != null) {
            existingSession.invalidate();
        }
        request.getSession(true).setAttribute(ACCOUNT_ID_ATTRIBUTE, accountId);
    }
}
