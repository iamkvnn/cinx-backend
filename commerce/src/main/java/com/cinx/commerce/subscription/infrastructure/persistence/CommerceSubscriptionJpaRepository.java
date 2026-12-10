package com.cinx.commerce.subscription.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

interface CommerceSubscriptionJpaRepository extends JpaRepository<CommerceSubscriptionJpaEntity, String> {
    List<CommerceSubscriptionJpaEntity> findAllBySubjectIdOrderByCreatedAtDesc(String subjectId);

    List<CommerceSubscriptionJpaEntity> findTop100ByProviderIsNotNullAndProviderSubscriptionRefIsNotNullOrderByUpdatedAtAsc();

    Optional<CommerceSubscriptionJpaEntity> findByProviderAndProviderAccountKeyAndProviderSubscriptionRef(
            String provider, String providerAccountKey, String providerSubscriptionRef);

    @Query("select distinct s.planVersionId from CommerceSubscriptionJpaEntity s"
            + " where s.id in (select p.subscriptionId from CurrentSubscriptionPointerJpaEntity p)")
    List<String> findCurrentPlanVersionIds();

    @Query("select s from CommerceSubscriptionJpaEntity s where s.planVersionId = :planVersionId"
            + " and s.id in (select p.subscriptionId from CurrentSubscriptionPointerJpaEntity p)")
    List<CommerceSubscriptionJpaEntity> findCurrentOnPlanVersion(String planVersionId);
}
