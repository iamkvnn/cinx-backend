package com.cinx.commerce.subscription.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuthEligibilityProjectionRepository extends JpaRepository<AuthEligibilityProjection, String> {
    /** The accounts whose last authorization event named the role; a plain substring match on the stored JSON list. */
    List<AuthEligibilityProjection> findByRolesJsonContaining(String role);
}
