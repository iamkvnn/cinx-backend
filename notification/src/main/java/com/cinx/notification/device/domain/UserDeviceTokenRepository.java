package com.cinx.notification.device.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Port: where device tokens are stored. */
public interface UserDeviceTokenRepository {
    Optional<UserDeviceToken> findByFcmToken(String fcmToken);

    List<UserDeviceToken> findByUserId(String userId);

    List<UserDeviceToken> findByUserIdIn(Collection<String> userIds);

    UserDeviceToken save(UserDeviceToken token);

    /** Deletes the token only when it belongs to the user; a missing or foreign token is a no-op. */
    void deleteByFcmTokenAndUserId(String fcmToken, String userId);
}
