package com.cinx.reporting.reporting.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/** One course on a paid order, with what it brought in after the voucher and the platform's share when it was sold. */
@Entity
@Table(name = "order_line_projection")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class OrderLineProjection {
    @Id
    private String id;
    private String orderId;
    private String courseId;
    private String title;
    @Column(precision = 19, scale = 2)
    private BigDecimal allocatedAmount;
    @Column(precision = 5, scale = 2)
    private BigDecimal platformFeePercent;
}
