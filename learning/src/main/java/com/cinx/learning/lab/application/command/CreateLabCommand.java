package com.cinx.learning.lab.application.command;

import com.cinx.learning.lab.domain.LabMode;

/** Starts an empty lab draft; FUNCTION when the mode is null. */
public record CreateLabCommand(LabMode mode) {
}
