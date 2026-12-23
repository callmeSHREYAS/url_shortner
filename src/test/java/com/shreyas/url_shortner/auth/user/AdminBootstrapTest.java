package com.shreyas.url_shortner.auth.user;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Set;

import jakarta.validation.Validator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;

@ExtendWith(MockitoExtension.class)
class AdminBootstrapTest {
    @Mock
    private UserService userService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private Validator validator;

    @Test
    void doesNothingWhenBootstrapCredentialsAreNotConfigured() {
        createBootstrap("", "").bootstrapWhenSqlReady(null);

        verify(userService, never()).existsByRole(Role.ADMIN);
        verify(userService, never()).save(any(User.class));
    }

    @Test
    void requiresBothBootstrapValues() {
        assertThrows(IllegalStateException.class,
                () -> createBootstrap("admin@example.com", "").bootstrapWhenSqlReady(null));

        verify(userService, never()).save(any(User.class));
    }

    @Test
    void createsBcryptAdministratorOnlyWhenNoAdminExists() {
        when(validator.validate(any(RegisterRequest.class))).thenReturn(Set.of());
        when(userService.existsByRole(Role.ADMIN)).thenReturn(false);
        when(passwordEncoder.encode("bootstrap-password")).thenReturn("$2b$12$encoded");

        createBootstrap(" Admin@Example.com ", "bootstrap-password").bootstrapWhenSqlReady(null);

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userService).save(userCaptor.capture());
        User administrator = userCaptor.getValue();
        assertEquals("Admin@Example.com", administrator.getEmail());
        assertEquals("Administrator", administrator.getDisplayName());
        assertEquals("$2b$12$encoded", administrator.getPasswordHash());
        assertEquals(Role.ADMIN, administrator.getRole());
        assertEquals(true, administrator.isEnabled());
    }

    @Test
    void doesNotCreateAnotherAdminWhenOneAlreadyExists() {
        when(userService.existsByRole(Role.ADMIN)).thenReturn(true);

        createBootstrap("admin@example.com", "bootstrap-password").bootstrapWhenSqlReady(null);

        verify(userService, never()).save(any(User.class));
        verify(passwordEncoder, never()).encode(any(String.class));
    }

    private AdminBootstrap createBootstrap(String email, String password) {
        return new AdminBootstrap(email, password, userService, passwordEncoder, validator);
    }
}
