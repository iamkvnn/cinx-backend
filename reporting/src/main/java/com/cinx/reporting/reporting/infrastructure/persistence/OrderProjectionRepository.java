package com.cinx.reporting.reporting.infrastructure.persistence;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public interface OrderProjectionRepository extends JpaRepository<OrderProjection, String> {
    long countByStatus(String status);

    List<OrderProjection> findByPlacedAtGreaterThanEqualAndPlacedAtLessThan(LocalDateTime from, LocalDateTime to);

    List<OrderProjection> findByStatusAndPaidAtGreaterThanEqualAndPaidAtLessThan(String status, LocalDateTime from, LocalDateTime to);

    @Query("select coalesce(sum(o.totalPrice - o.discounted), 0) from OrderProjection o where o.status = 'PAID'")
    BigDecimal paidRevenue();
}
