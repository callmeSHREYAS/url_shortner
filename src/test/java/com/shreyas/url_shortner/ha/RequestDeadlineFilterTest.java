package com.shreyas.url_shortner.ha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestDeadlineFilterTest {
    private final RequestDeadlineFilter filter = new RequestDeadlineFilter();

    @Test
    void replacesLateSuccessfulResponsesWithServiceUnavailable() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/redirect");
        request.addHeader("X-Request-Start", Double.toString(
                (System.currentTimeMillis() - 4_000) / 1_000.0));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
                ((HttpServletResponse) res).getWriter().write("redirect"));

        assertEquals(HttpServletResponse.SC_SERVICE_UNAVAILABLE, response.getStatus());
        assertTrue(response.getContentAsString().contains("Request deadline exceeded"));
    }

    @Test
    void preservesExistingClientErrorsAfterTheDeadline() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/register");
        request.addHeader("X-Request-Start", Double.toString(
                (System.currentTimeMillis() - 4_000) / 1_000.0));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            ((HttpServletResponse) res).setStatus(HttpServletResponse.SC_BAD_REQUEST);
            ((HttpServletResponse) res).getWriter().write("validation");
        });

        assertEquals(HttpServletResponse.SC_BAD_REQUEST, response.getStatus());
        assertEquals("validation", response.getContentAsString());
    }
}
