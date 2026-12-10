package com.cinx.common.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ProblemDetailFactoryTest {

    @Test
    void aStringCodeBuildsTheSameShapeAsAnErrorCode() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/auth/login");

        ProblemDetail problem = ProblemDetailFactory.create(HttpStatus.LOCKED, "ACCOUNT_LOCKED", "ACCOUNT_LOCKED",
                "Try later", request);

        assertThat(problem.getStatus()).isEqualTo(423);
        assertThat(problem.getType().toString()).isEqualTo("urn:cinx:problem:account-locked");
        assertThat(problem.getTitle()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(problem.getDetail()).isEqualTo("Try later");
        assertThat(problem.getInstance().toString()).isEqualTo("/api/v1/auth/login");
        assertThat(problem.getProperties()).containsEntry("code", "ACCOUNT_LOCKED").containsKeys("timestamp", "traceId");
    }
}
