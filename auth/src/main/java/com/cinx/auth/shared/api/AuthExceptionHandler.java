package com.cinx.auth.shared.api;

import com.cinx.auth.shared.application.AuthException;
import com.cinx.common.exception.ProblemDetailFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Renders {@link AuthException} as a problem detail carrying the contract's {@code code} and extra properties. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuthExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ProblemDetail> handle(AuthException ex, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetailFactory.create(ex.status(), ex.code(), ex.code(), ex.getMessage(), request);
        ex.properties().forEach(problem::setProperty);
        return ResponseEntity.status(ex.status()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
}
