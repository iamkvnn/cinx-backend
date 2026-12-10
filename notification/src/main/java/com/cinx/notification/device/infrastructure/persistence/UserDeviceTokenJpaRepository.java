package com.cinx.notification.device.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

interface UserDeviceTokenJpaRepository extends JpaRepository<UserDeviceTokenJpaEntity, String> {
    Optional<UserDeviceTokenJpaEntity> findByFcmToken(String fcmToken);

    List<UserDeviceTokenJpaEntity> findByUserId(String userId);

    List<UserDeviceTokenJpaEntity> findByUserIdIn(Collection<String> userIds);

    @Modifying
    @Query("DELETE FROM UserDeviceTokenJpaEntity t WHERE t.fcmToken = :fcmToken AND t.userId = :userId")
    int deleteByFcmTokenAndUserId(String fcmToken, String userId);
}
