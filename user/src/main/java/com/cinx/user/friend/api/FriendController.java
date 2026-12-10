package com.cinx.user.friend.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.user.friend.api.dto.request.SendFriendRequestRequest;
import com.cinx.user.friend.api.dto.response.FriendPageResponse;
import com.cinx.user.friend.api.dto.response.FriendRelationResponse;
import com.cinx.user.friend.api.dto.response.FriendRequestResponse;
import com.cinx.user.friend.api.dto.response.SentFriendRequestResponse;
import com.cinx.user.friend.api.mapper.FriendResponses;
import com.cinx.user.friend.application.IFriendService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** The caller's friends and friend requests (contract J2); reads need user.profile.read.self, changes user.profile.update.self. */
@RestController
@RequestMapping("/api/v1/users/me")
@RequiredArgsConstructor
public class FriendController {
    private final IFriendService friends;

    @GetMapping("/friends")
    @PreAuthorize("hasAuthority('PERM_user.profile.read.self')")
    @Operation(summary = "My friends, newest first", security = @SecurityRequirement(name = "bearer-jwt"))
    public ApiResponse<FriendPageResponse> list(@RequestParam(required = false) String cursor,
                                                @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.success("Friends fetched successfully",
                FriendResponses.page(friends.friends(AuthenticationUtil.extractUserId(), cursor, limit)));
    }

    @GetMapping("/friends/relations")
    @PreAuthorize("hasAuthority('PERM_user.profile.read.self')")
    @Operation(summary = "Where I stand with each of at most 50 users", security = @SecurityRequirement(name = "bearer-jwt"))
    public ApiResponse<Map<String, FriendRelationResponse>> relations(@RequestParam(required = false) List<String> userIds) {
        return ApiResponse.success("Friend relations fetched successfully",
                FriendResponses.relations(friends.relations(AuthenticationUtil.extractUserId(), userIds)));
    }

    @DeleteMapping("/friends/{userId}")
    @PreAuthorize("hasAuthority('PERM_user.profile.update.self')")
    @Operation(summary = "Unfriend; the other user is not told", security = @SecurityRequirement(name = "bearer-jwt"))
    public ResponseEntity<Void> unfriend(@PathVariable String userId) {
        friends.unfriend(AuthenticationUtil.extractUserId(), userId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/friend-requests")
    @PreAuthorize("hasAuthority('PERM_user.profile.read.self')")
    @Operation(summary = "My open friend requests, incoming or outgoing", security = @SecurityRequirement(name = "bearer-jwt"))
    public ApiResponse<List<FriendRequestResponse>> requests(@RequestParam(defaultValue = "incoming") String direction) {
        boolean incoming = switch (direction) {
            case "incoming" -> true;
            case "outgoing" -> false;
            default -> throw new BadRequestException(ErrorCode.BAD_REQUEST, "direction is incoming or outgoing");
        };
        return ApiResponse.success("Friend requests fetched successfully",
                friends.requests(AuthenticationUtil.extractUserId(), incoming).stream().map(FriendResponses::request).toList());
    }

    @PostMapping("/friend-requests")
    @PreAuthorize("hasAuthority('PERM_user.profile.update.self')")
    @Operation(summary = "Ask a user to be friends; accepts theirs when they already asked", security = @SecurityRequirement(name = "bearer-jwt"))
    public ResponseEntity<ApiResponse<SentFriendRequestResponse>> send(@Valid @RequestBody SendFriendRequestRequest request) {
        SentFriendRequestResponse sent = FriendResponses.sent(friends.send(AuthenticationUtil.extractUserId(), request.userId()));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Friend request sent", sent));
    }

    @PostMapping("/friend-requests/{id}/accept")
    @PreAuthorize("hasAuthority('PERM_user.profile.update.self')")
    @Operation(summary = "Accept a request addressed to me", security = @SecurityRequirement(name = "bearer-jwt"))
    public ResponseEntity<Void> accept(@PathVariable String id) {
        friends.accept(AuthenticationUtil.extractUserId(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/friend-requests/{id}/decline")
    @PreAuthorize("hasAuthority('PERM_user.profile.update.self')")
    @Operation(summary = "Decline a request addressed to me; the sender is not told", security = @SecurityRequirement(name = "bearer-jwt"))
    public ResponseEntity<Void> decline(@PathVariable String id) {
        friends.decline(AuthenticationUtil.extractUserId(), id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/friend-requests/{id}")
    @PreAuthorize("hasAuthority('PERM_user.profile.update.self')")
    @Operation(summary = "Cancel a request I sent", security = @SecurityRequirement(name = "bearer-jwt"))
    public ResponseEntity<Void> cancel(@PathVariable String id) {
        friends.cancel(AuthenticationUtil.extractUserId(), id);
        return ResponseEntity.noContent().build();
    }
}
