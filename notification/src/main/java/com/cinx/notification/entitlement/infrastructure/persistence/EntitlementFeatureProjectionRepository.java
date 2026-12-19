package com.cinx.notification.entitlement.infrastructure.persistence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EntitlementFeatureProjectionRepository extends JpaRepository<EntitlementFeatureProjection, Long> {
    /** A bulk delete runs at once: a derived delete is queued, so the snapshot's new rows were inserted first and hit the unique key. */
    @Modifying(flushAutomatically = true)
    @Query("delete from EntitlementFeatureProjection f where f.userId = :userId")
    void deleteAllByUserId(@Param("userId") String userId);
}
