package com.cinx.learning.catalog.application.command;

/** The kit as the instructor edited it; every field is optional and a missing one clears it. */
public record SaveBrandKitCommand(String displayName, String logoLightKey, String logoDarkKey, String brandColor, String accentColor) {
}
