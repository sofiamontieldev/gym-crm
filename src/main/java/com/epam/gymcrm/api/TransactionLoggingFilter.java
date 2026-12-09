package com.epam.gymcrm.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TransactionLoggingFilter extends OncePerRequestFilter {

    public static final String TRANSACTION_ID = "transactionId";
    public static final String HEADER = "X-Transaction-Id";
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final String LOG_ID = "logTransactionId";
    private static final Logger log = LoggerFactory.getLogger(TransactionLoggingFilter.class);

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String suppliedId = request.getHeader(HEADER);
        String transactionId = resolveTransactionId(suppliedId);
        long started = System.nanoTime();
        MDC.put(TRANSACTION_ID, transactionId);
        MDC.put(LOG_ID, transactionId.equals(suppliedId) && !isUuid(suppliedId)
                ? UUID.randomUUID().toString() : transactionId);
        response.setHeader(HEADER, transactionId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - started) / 1_000_000;
            Object route = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            if (response.getStatus() >= 400) {
                log.warn("HTTP {} {} completed with status {} in {} ms",
                        request.getMethod(), route, response.getStatus(), durationMs);
            } else {
                log.info("HTTP {} {} completed with status {} in {} ms",
                        request.getMethod(), route, response.getStatus(), durationMs);
            }
            MDC.remove(TRANSACTION_ID);
            MDC.remove(LOG_ID);
        }
    }

    private static boolean isUuid(String id) {
        try {
            return UUID.fromString(id).toString().equalsIgnoreCase(id);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    static String resolveTransactionId(String candidate) {
        return candidate != null && SAFE_ID.matcher(candidate).matches()
                ? candidate
                : UUID.randomUUID().toString();
    }
}
