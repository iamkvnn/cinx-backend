package com.cinx.learning.lab.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.lab.api.dto.response.LabBundleResponse;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabReleaseService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The runner's read of a release, hidden tests included: its own service identity and permission only. */
@RestController
@RequestMapping("/internal/labs")
@RequiredArgsConstructor
public class InternalLabController {
    private final ILabReleaseService releases;
    private final LabApiMapper mapper;

    @GetMapping("/releases/{releaseId}/bundle")
    @PreAuthorize("hasAuthority('PERM_learning.internal.lab.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-runner-service')")
    public ApiResponse<LabBundleResponse> bundle(@PathVariable String releaseId) {
        return ApiResponse.success("Bundle fetched", mapper.toResponse(releases.runnerBundle(releaseId)));
    }
}
