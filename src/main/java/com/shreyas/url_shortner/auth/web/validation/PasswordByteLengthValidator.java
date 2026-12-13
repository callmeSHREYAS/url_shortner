package com.shreyas.url_shortner.auth.web.validation;

import java.nio.charset.StandardCharsets;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class PasswordByteLengthValidator implements ConstraintValidator<PasswordByteLength, String> {
    @Override
    public boolean isValid(String password, ConstraintValidatorContext context) {
        if (password == null) {
            return true;
        }

        // BCrypt only processes up to 72 bytes, so count UTF-8 bytes rather than Java characters.
        int passwordBytes = password.getBytes(StandardCharsets.UTF_8).length;
        return passwordBytes >= 8 && passwordBytes <= 72;
    }
}
