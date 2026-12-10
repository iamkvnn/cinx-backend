package com.cinx.user.profile.application.command;

/** An instructor application; {@code cvFileKey} names a private CV the caller uploaded, {@code bio} replaces the profile's. */
public record InstructorApplicationCommand(String cvFileKey, String bio) {
}
