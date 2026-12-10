package com.cinx.auth.account.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

interface ExternalIdentityJpaRepository extends JpaRepository<ExternalIdentityJpaEntity, String> {
    Optional<ExternalIdentityJpaEntity> findByProviderAndSubject(String provider, String subject);
}
