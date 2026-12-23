package com.shreyas.url_shortner.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.shreyas.url_shortner.account.dto.SignInRequest;
import com.shreyas.url_shortner.account.dto.SignUpRequest;
import com.shreyas.url_shortner.ha.SqlReadinessService;

@ExtendWith(MockitoExtension.class)
class AccountServiceTest {
    @Mock
    private UserAccountRepository accountRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private SqlReadinessService sqlReadinessService;

    @InjectMocks
    private AccountService accountService;

    @Test
    void signUpNormalizesEmailAndStoresOnlyEncodedPassword() {
        when(accountRepository.existsByEmail("person@example.com")).thenReturn(false);
        when(passwordEncoder.encode("strong-password")).thenReturn("bcrypt-hash");
        when(accountRepository.save(any(UserAccount.class))).thenAnswer(invocation -> {
            UserAccount account = invocation.getArgument(0);
            return account;
        });

        var response = accountService.signUp(
                new SignUpRequest("  Sam  ", " Person@Example.com ", "strong-password"));

        ArgumentCaptor<UserAccount> savedAccount = ArgumentCaptor.forClass(UserAccount.class);
        verify(accountRepository).save(savedAccount.capture());
        assertEquals("Sam", savedAccount.getValue().getDisplayName());
        assertEquals("person@example.com", savedAccount.getValue().getEmail());
        assertEquals("bcrypt-hash", savedAccount.getValue().getPasswordHash());
        assertEquals("person@example.com", response.email());
    }

    @Test
    void signUpRejectsAnExistingEmail() {
        when(accountRepository.existsByEmail("person@example.com")).thenReturn(true);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> accountService.signUp(
                        new SignUpRequest("Sam", "Person@example.com", "strong-password")));

        assertEquals(HttpStatus.CONFLICT, exception.getStatusCode());
    }

    @Test
    void signInReturnsTheAccountProfileForValidCredentials() {
        UserAccount account = new UserAccount();
        account.setDisplayName("Sam");
        account.setEmail("person@example.com");
        account.setPasswordHash("bcrypt-hash");
        when(accountRepository.findByEmail("person@example.com")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("strong-password", "bcrypt-hash")).thenReturn(true);

        var response = accountService.signIn(new SignInRequest("Person@example.com", "strong-password"));

        assertEquals("Sam", response.displayName());
        assertEquals("person@example.com", response.email());
    }

    @Test
    void signInRejectsAnIncorrectPassword() {
        UserAccount account = new UserAccount();
        account.setEmail("person@example.com");
        account.setPasswordHash("bcrypt-hash");
        when(accountRepository.findByEmail("person@example.com")).thenReturn(Optional.of(account));
        when(passwordEncoder.matches("wrong-password", "bcrypt-hash")).thenReturn(false);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> accountService.signIn(new SignInRequest("Person@example.com", "wrong-password")));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    }
}
