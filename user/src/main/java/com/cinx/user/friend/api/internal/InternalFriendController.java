package com.cinx.user.friend.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.user.friend.api.dto.response.FriendIdsResponse;
import com.cinx.user.friend.application.IFriendService;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A user's friends for the campus service (who sees whose place and status); contracts/openapi/cinx-internal.yaml. */
@Hidden
@RestController
@RequestMapping("/internal/users")
@RequiredArgsConstructor
public class InternalFriendController {
    private final IFriendService friends;

    @GetMapping("/{userId}/friends")
    @PreAuthorize("hasAuthority('PERM_user.internal.friends.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ApiResponse<FriendIdsResponse> friendIds(@PathVariable String userId) {
        return ApiResponse.success("Friends fetched successfully", new FriendIdsResponse(friends.friendIdsOf(userId)));
    }
}
