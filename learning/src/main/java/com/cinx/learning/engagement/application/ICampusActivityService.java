package com.cinx.learning.engagement.application;

/** Credits a learner for an activity finished on the campus: XP by learning's own rules, and the day for the streak. */
public interface ICampusActivityService {
    /** @return the XP awarded, 0 when the activity earns none */
    int credit(String userId, String activity, Integer correct, Integer minutes);
}
