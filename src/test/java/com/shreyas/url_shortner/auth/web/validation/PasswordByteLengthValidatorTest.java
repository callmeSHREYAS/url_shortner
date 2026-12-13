package com.shreyas.url_shortner.auth.web.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.shreyas.url_shortner.auth.web.dto.RegisterRequest;

class PasswordByteLengthValidatorTest {
    private static Validator validator;
    private static ValidatorFactory validatorFactory;

    @BeforeAll
    static void setUpValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void closeValidatorFactory() {
        validatorFactory.close();
    }

    @Test
    void acceptsPasswordWithinUtf8ByteBounds() {
        RegisterRequest request = new RegisterRequest("person@example.com", "Person", "é".repeat(36));

        assertEquals(Set.of(), validator.validate(request));
    }

    @Test
    void rejectsPasswordAboveBcryptByteLimitEvenWhenCharacterCountIsBelowLimit() {
        RegisterRequest request = new RegisterRequest("person@example.com", "Person", "é".repeat(37));

        assertEquals(1, validator.validate(request).size());
    }

    @Test
    void rejectsPasswordBelowMinimumByteLength() {
        RegisterRequest request = new RegisterRequest("person@example.com", "Person", "1234567");

        assertEquals(1, validator.validate(request).size());
    }
}
