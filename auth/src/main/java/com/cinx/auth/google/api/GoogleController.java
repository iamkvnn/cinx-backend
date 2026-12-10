package com.cinx.auth.google.api;

import com.cinx.auth.google.api.dto.GoogleRequest;
import com.cinx.auth.google.application.GoogleSignInService;
import com.cinx.auth.shared.api.AuthResponses;
import com.cinx.common.dto.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class GoogleController {
    private final GoogleSignInService google;

    @PostMapping("/google")
    ApiResponse<Object> signIn(@Valid @RequestBody GoogleRequest request) {
        return ApiResponse.success("Signed in", AuthResponses.outcome(google.signIn(request.idToken(), request.client(),
                request.deviceName())));
    }
}
