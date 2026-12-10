package com.cinx.common.security;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ProblemDetailResponseWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Answers an authenticated but refused request with a 403 problem+json, or the MFA step-up code. */
@Component
public class JwtAccessDeniedHandler implements AccessDeniedHandler {

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException accessDeniedException) throws IOException {
        ErrorCode errorCode = accessDeniedException instanceof MfaStepUpRequiredException
                ? ErrorCode.MFA_STEP_UP_REQUIRED : ErrorCode.FORBIDDEN;
        ProblemDetailResponseWriter.write(request, response, HttpStatus.FORBIDDEN, errorCode,
                errorCode == ErrorCode.MFA_STEP_UP_REQUIRED ? "MFA step-up required" : "Access denied");
    }
}
