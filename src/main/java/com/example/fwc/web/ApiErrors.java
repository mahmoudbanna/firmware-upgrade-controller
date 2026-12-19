package com.example.fwc.web;

import java.io.UncheckedIOException;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps engine exceptions to HTTP problem responses (RFC 9457):
 * <ul>
 *   <li>{@link IllegalArgumentException}: 400, invalid request or no eligible devices</li>
 *   <li>{@link NoSuchElementException}: 404, unknown campaign</li>
 *   <li>{@link IllegalStateException}: 409, action not allowed in the campaign's status</li>
 *   <li>{@link UncheckedIOException}: 502, the simulator could not be reached</li>
 * </ul>
 * Anything else is a 500 from Spring's default handling.
 */
@RestControllerAdvice
class ApiErrors {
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
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Simulator unavailable");
    }
}
