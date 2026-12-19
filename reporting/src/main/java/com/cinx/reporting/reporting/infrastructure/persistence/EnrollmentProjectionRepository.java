package com.cinx.reporting.reporting.infrastructure.persistence;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EnrollmentProjectionRepository extends JpaRepository<EnrollmentProjection, String> {
    java.util.List<EnrollmentProjection> findByGrantedAtGreaterThanEqualAndGrantedAtLessThan(java.time.LocalDateTime from, java.time.LocalDateTime to);
}
