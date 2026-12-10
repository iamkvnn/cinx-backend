package com.cinx.commerce.shared.infrastructure.messaging;

import com.cinx.common.messaging.OutboxMessageBase;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

/** Commerce's outbox row: the shared shape, in commerce's own table. */
@Entity
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@Table(name = "commerce_outbox", indexes = {
        @Index(name = "idx_commerce_outbox_pending", columnList = "status,nextAttemptAt,createdAt")
})
public class CommerceOutbox extends OutboxMessageBase {
}
