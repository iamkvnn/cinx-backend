package com.cinx.notification.device.application;

import com.cinx.notification.device.application.command.RegisterDeviceTokenCommand;

import java.util.Collection;
import java.util.List;

public interface IDeviceTokenService {
    void register(String userId, RegisterDeviceTokenCommand command);
    void unregister(String userId, String fcmToken);
    List<String> findTokens(String userId);

    /** The tokens of all the users in one query. */
    List<String> findTokens(Collection<String> userIds);
}
