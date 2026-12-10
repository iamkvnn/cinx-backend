package com.cinx.learning.catalog.application;

/**
 * One user's access to one course, resolved once for a request: each fact (membership, policy, grant,
 * entitlement, subscription) is read at most once however many rules ask for it.
 */
public interface CourseAccess {
    /** The user may read the course (an admin, a team member, or holds a grant, entitlement or subscription). */
    boolean canRead();

    /** The user may manage the course: the update-any permission or an active team member. */
    boolean canManage();

    boolean isAdmin();

    boolean isActiveMember();

    /** An active enrollment, grant or entitlement. */
    boolean isEnrolled();

    /** The course's access policy opens it to a subscriber the user's subscription covers. */
    boolean hasSubscriptionAccess();
}
