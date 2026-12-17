package com.cinx.commerce.subscription.domain;

import java.util.List;
import java.util.Optional;

/** Port: where the idempotent commands of a subject are stored. */
public interface SubscriptionCommandRepository {
    Optional<SubscriptionCommand> findById(String commandId);

    Optional<SubscriptionCommand> findBySubjectIdAndIdempotencyKey(String subjectId, String idempotencyKey);

    /** Stores the command, or returns nothing when the subject already has a command with that idempotency key. */
    Optional<SubscriptionCommand> insertIfAbsent(SubscriptionCommand command);

    /** The subject's changes the billing provider has accepted and the webhook has not yet confirmed, newest first. */
    List<SubscriptionCommand> findPendingChanges(String subjectId);

    SubscriptionCommand save(SubscriptionCommand command);
}
