package com.example.fwc.web;

import com.example.fwc.analytics.PinotClient.PinotException;
import java.io.UncheckedIOException;
import java.util.NoSuchElementException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

/**
 * Maps engine exceptions to HTTP problem responses (RFC 9457):
 * <ul>
 *   <li>{@link IllegalArgumentException}: 400, invalid request or no eligible devices</li>
 *   <li>{@link NoSuchElementException}: 404, unknown campaign</li>
 *   <li>{@link IllegalStateException}: 409, action not allowed in the campaign's status</li>
 *   <li>{@link UncheckedIOException}: 502, the simulator could not be reached</li>
 *   <li>{@link PinotException}: 503, analytics are down; everything else keeps working</li>
 *   <li>{@link PessimisticLockingFailureException}: 503, still conflicting after the retries</li>
 * </ul>
 * Anything else is a 500 from Spring's default handling.
 */
@RestControllerAdvice
class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(Exception e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail notFound(Exception e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(Exception e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(UncheckedIOException.class)
    ProblemDetail upstream(Exception e) {
        log.warn("Simulator unavailable: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Simulator unavailable");
    }

    /** A live-stream client closed its connection: nobody is left to answer. */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    void disconnected() {}

    @ExceptionHandler(PinotException.class)
    ProblemDetail analytics(Exception e) {
        log.warn("Analytics unavailable: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Analytics unavailable");
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail busy(Exception e) {
        log.error("Lock conflict not resolved by retries", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Busy, try again");
    }
}
