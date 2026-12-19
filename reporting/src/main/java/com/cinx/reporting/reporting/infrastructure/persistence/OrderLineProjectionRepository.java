package com.cinx.reporting.reporting.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface OrderLineProjectionRepository extends JpaRepository<OrderLineProjection, String> {
    List<OrderLineProjection> findByOrderIdIn(Collection<String> orderIds);

    List<OrderLineProjection> findByCourseIdIn(Collection<String> courseIds);

    void deleteByOrderId(String orderId);
}
