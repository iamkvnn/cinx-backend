package com.cinx.user.friend.api;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ProblemDetailFactory;
import com.cinx.user.friend.application.FriendLimitReachedException;
import com.cinx.user.friend.application.FriendRequestRateLimitedException;
import com.cinx.user.friend.domain.FriendRules;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.net.URI;

/**
 * The two friend answers the shared handler cannot give: 429 for the day's requests, and the contract's own code
 * FRIEND_LIMIT on a 409 (kept here rather than in common's ErrorCode, since no other service uses it).
 */
@RestControllerAdvice(assignableTypes = FriendController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class FriendExceptionHandler {
    @ExceptionHandler(FriendRequestRateLimitedException.class)
    public ResponseEntity<ProblemDetail> rateLimited(FriendRequestRateLimitedException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(FriendRules.REQUEST_WINDOW.toSeconds()))
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemDetailFactory.create(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.QUOTA_EXCEEDED, ex.getMessage(), request));
    }

    @ExceptionHandler(FriendLimitReachedException.class)
    public ResponseEntity<ProblemDetail> limit(FriendLimitReachedException ex, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetailFactory.create(HttpStatus.CONFLICT, ex.getErrorCode(), ex.getMessage(), request);
        problem.setType(URI.create("urn:cinx:problem:friend-limit"));
        problem.setTitle("Friend limit reached");
        problem.setProperty("code", FriendLimitReachedException.CODE);
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }
}
