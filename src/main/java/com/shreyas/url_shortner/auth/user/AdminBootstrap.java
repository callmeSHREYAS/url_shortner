package com.shreyas.url_shortner.auth.user;

import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;
import com.shreyas.url_shortner.ha.SqlReadinessService.SqlReadyEvent;

@Component
public class AdminBootstrap {
    private static final Logger logger = LoggerFactory.getLogger(AdminBootstrap.class);

    private final String adminEmail;
    private final String adminPassword;
    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final Validator validator;

    public AdminBootstrap(
            @Value("${ADMIN_EMAIL:}") String adminEmail,
            @Value("${ADMIN_PASSWORD:}") String adminPassword,
            UserService userService,
            PasswordEncoder passwordEncoder,
            Validator validator) {
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.validator = validator;
    }

    @EventListener
    public void bootstrapWhenSqlReady(SqlReadyEvent event) {
        boolean hasEmail = hasText(adminEmail);
        boolean hasPassword = hasText(adminPassword);
        if (!hasEmail && !hasPassword) {
            return;
        }
        if (!hasEmail || !hasPassword) {
            throw new IllegalStateException("Set both ADMIN_EMAIL and ADMIN_PASSWORD to bootstrap an administrator.");
        }

        if (userService.existsByRole(Role.ADMIN)) {
            logger.info("Administrator bootstrap skipped because an administrator already exists.");
            return;
        }

        String normalizedEmail = adminEmail.trim();
        Set<ConstraintViolation<RegisterRequest>> violations =
                validator.validate(new RegisterRequest(normalizedEmail, "Administrator", adminPassword));
        if (!violations.isEmpty()) {
            throw new IllegalStateException(
                    "ADMIN_EMAIL or ADMIN_PASSWORD does not meet the authentication registration requirements.");
        }

        User administrator = new User();
        administrator.setEmail(normalizedEmail);
        administrator.setDisplayName("Administrator");
        administrator.setPasswordHash(passwordEncoder.encode(adminPassword));
        administrator.setRole(Role.ADMIN);
        administrator.setEnabled(true);

        try {
            userService.save(administrator);
        } catch (DataIntegrityViolationException exception) {
            if (userService.existsByRole(Role.ADMIN)) {
                logger.info("Administrator bootstrap skipped because another instance created it.");
                return;
            }
            throw new IllegalStateException("Could not create the configured administrator account.", exception);
        }

        logger.info("Configured administrator account created.");
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
