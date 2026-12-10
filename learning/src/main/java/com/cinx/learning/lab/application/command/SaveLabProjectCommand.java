package com.cinx.learning.lab.application.command;

import com.cinx.learning.lab.domain.LabFileRole;

import java.math.BigDecimal;
import java.util.List;

/**
 * A PROJECT's whole draft as the Studio holds it; a save replaces the stored draft. A field left null keeps its stored
 * value; the stack's own files are restored whatever {@code files} says.
 */
public record SaveLabProjectCommand(
        String stackId,
        String statement,
        Integer estimatedMinutes,
        BigDecimal passScore,
        Integer maxSubmissions,
        Integer timeLimitSec,
        Integer memoryLimitMb,
        List<String> hints,
        List<File> files) {

    public SaveLabProjectCommand {
        hints = hints == null ? List.of() : hints;
        files = files == null ? List.of() : files;
    }

    /** {@code role} null takes the role the stack catalog gives the path; {@code starter} is read only when {@code starterEdited} */
    public record File(String path, LabFileRole role, String solution, String starter, boolean starterEdited) {
    }
}
