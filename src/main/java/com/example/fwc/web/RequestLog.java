package com.example.fwc.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * One line per API request. Operator actions are INFO; device callbacks and reads are DEBUG, since
 * they are frequent and the engine logs what they change. Errors are WARN.
 */
@ConditionalOnProperty("fwc.api-enabled")
@Component
class RequestLog extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLog.class);

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator") || path.equals("/stream");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        int status = 500; // what the client gets if the chain throws
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            boolean operator = request.getMethod().equals("POST") && request.getRequestURI().startsWith("/campaigns");
            var level = status >= 400 ? Level.WARN : operator ? Level.INFO : Level.DEBUG;
            log.atLevel(level).log("Request: {} {} status={} ms={}", request.getMethod(), request.getRequestURI(), status,
                    (System.nanoTime() - start) / 1_000_000);
        }
    }
}
