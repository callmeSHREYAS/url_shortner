package com.shreyas.url_shortner.ha;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestDeadlineFilter extends OncePerRequestFilter {
    private static final String REQUEST_START_HEADER = "X-Request-Start";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        long startNanos = requestStartNanos(request.getHeader(REQUEST_START_HEADER));
        ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);

        try (RequestDeadline.Scope ignored = RequestDeadline.start(startNanos)) {
            filterChain.doFilter(request, wrappedResponse);
            if (wrappedResponse.getStatus() < HttpServletResponse.SC_BAD_REQUEST
                    && RequestDeadline.isExpired()) {
                wrappedResponse.reset();
                wrappedResponse.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                wrappedResponse.setContentType("application/json");
                wrappedResponse.getWriter().write(
                        "{\"status\":503,\"error\":\"Service Unavailable\","
                                + "\"message\":\"Request deadline exceeded\",\"timestamp\":\""
                                + Instant.now() + "\"}");
            }
        } finally {
            wrappedResponse.copyBodyToResponse();
        }
    }

    private long requestStartNanos(String value) {
        if (value == null || value.isBlank()) {
            return System.nanoTime();
        }
        try {
            double epochSeconds = Double.parseDouble(value);
            if (!Double.isFinite(epochSeconds) || epochSeconds <= 0) {
                return System.nanoTime();
            }
            double elapsedSeconds = Instant.now().toEpochMilli() / 1000.0 - epochSeconds;
            if (elapsedSeconds < 0) {
                return System.nanoTime();
            }
            if (elapsedSeconds >= RequestDeadline.REQUEST_BUDGET.toMillis() / 1000.0) {
                return System.nanoTime() - RequestDeadline.REQUEST_BUDGET.toNanos() - 1;
            }
            return System.nanoTime() - TimeUnit.MILLISECONDS.toNanos((long) (elapsedSeconds * 1000));
        } catch (NumberFormatException exception) {
            return System.nanoTime();
        }
    }
}
