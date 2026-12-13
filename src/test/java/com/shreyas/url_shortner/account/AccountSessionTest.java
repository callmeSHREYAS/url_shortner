package com.shreyas.url_shortner.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AccountSessionTest {
    @Mock
    private HttpServletRequest request;

    @Mock
    private HttpSession session;

    @Test
    void requiresAnAccountIdFromTheServerSession() {
        when(request.getSession(false)).thenReturn(session);
        when(session.getAttribute(AccountController.ACCOUNT_ID_ATTRIBUTE)).thenReturn(42L);

        assertEquals(42L, new AccountSession().requireAccountId(request));
    }

    @Test
    void rejectsRequestsWithoutASignedInSession() {
        when(request.getSession(false)).thenReturn(null);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> new AccountSession().requireAccountId(request));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.getStatusCode());
    }
}
