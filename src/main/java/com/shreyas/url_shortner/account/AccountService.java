package com.shreyas.url_shortner.account;

import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.account.dto.AccountResponse;
import com.shreyas.url_shortner.account.dto.SignInRequest;
import com.shreyas.url_shortner.account.dto.SignUpRequest;
import com.shreyas.url_shortner.ha.SqlReadinessService;

@Service
public class AccountService {
    private final UserAccountRepository accountRepository;
    private final PasswordEncoder passwordEncoder;
    private final SqlReadinessService sqlReadinessService;

    public AccountService(
            UserAccountRepository accountRepository,
            PasswordEncoder passwordEncoder,
            SqlReadinessService sqlReadinessService) {
        this.accountRepository = accountRepository;
        this.passwordEncoder = passwordEncoder;
        this.sqlReadinessService = sqlReadinessService;
    }

    @Transactional
    public AccountResponse signUp(SignUpRequest request) {
        String email = normalizeEmail(request.email());
        sqlReadinessService.requireReadyForRequest();
        if (accountRepository.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account with this email already exists");
        }

        UserAccount account = new UserAccount();
        account.setDisplayName(request.displayName().trim());
        account.setEmail(email);
        account.setPasswordHash(passwordEncoder.encode(request.password()));

        return toResponse(accountRepository.save(account));
    }

    @Transactional(readOnly = true)
    public AccountResponse signIn(SignInRequest request) {
        String email = normalizeEmail(request.email());
        sqlReadinessService.requireReadyForRequest();
        UserAccount account = accountRepository.findByEmail(email)
                .filter(candidate -> passwordEncoder.matches(request.password(), candidate.getPasswordHash()))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Email or password is incorrect"));

        return toResponse(account);
    }

    @Transactional(readOnly = true)
    public AccountResponse getAccount(Long id) {
        sqlReadinessService.requireReadyForRequest();
        return accountRepository.findById(id)
                .map(this::toResponse)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Your sign-in has expired. Please sign in again."));
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private AccountResponse toResponse(UserAccount account) {
        return new AccountResponse(account.getId(), account.getDisplayName(), account.getEmail());
    }
}
