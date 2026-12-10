package com.cinx.notification.notification.infrastructure.client;

import com.cinx.common.dto.ApiResponse;
import com.cinx.notification.notification.infrastructure.client.dto.user.UserDto;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "user", path = "/internal", configuration = UserServiceFeignConfig.class)
public interface UserClient {
    @GetMapping("/users/{id}")
    ApiResponse<UserDto> getUserById(@PathVariable("id") String id);

    /** Several users in one call; an id the user service does not know is simply absent from the answer. */
    @GetMapping("/user-ids")
    ApiResponse<List<UserDto>> getUsersByIds(@RequestParam("ids") List<String> ids);
}
