package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.cinx.learning.lab.domain.LabLimits.*;

/**
 * Holds a saved ENVIRONMENT draft to the environment catalog's limits: image, script sizes, session length, preview port,
 * work directory, the recipe against the catalog's allow-lists, and the steps. A draft may be incomplete (no step yet): completeness is the check's job.
 */
@Component
@RequiredArgsConstructor
class LabEnvironmentValidator {
    private static final Pattern APP_DIR = Pattern.compile("[A-Za-z0-9._/-]+");
    static final String HOME = "/home/learner";
    static final int MAX_TITLE_CHARS = 200;
    private static final Pattern STEP_ID = Pattern.compile("[A-Za-z0-9_-]{1,36}");
    private static final Pattern FILE_PATH = Pattern.compile("[A-Za-z0-9._@+-]++(/[A-Za-z0-9._@+-]++)*+");
    private static final Pattern DIR = Pattern.compile("/[A-Za-z0-9._@+-]++(/[A-Za-z0-9._@+-]++)*+");

    private final LabEnvironmentCatalog catalog;

    /**
     * @param profile the profile the draft will have after this save
     * @param imageId the image the draft will have after this save
     * @param recipe the recipe the draft will have after this save, never null
     */
    void validate(SaveLabEnvironmentCommand draft, LabMachineProfile profile, String imageId, LabRecipe recipe) {
        if (profile == LabMachineProfile.STANDARD && draft.setupScript() != null && !draft.setupScript().isBlank()) {
            throw new BadRequestException(ErrorCode.LAB_SETUP_NEEDS_ROOT, "A setup script runs as root: it needs the ROOT machine profile",
                    Map.of("errors", List.of(error("setupScript", "must be empty on the STANDARD profile; use the recipe"))));
        }
        List<FieldValidationError> errors = new ArrayList<>();
        LabEnvironmentCatalog.Scripts scripts = catalog.scripts();
        if (draft.imageId() != null && catalog.find(draft.imageId()).isEmpty()) {
            errors.add(error("imageId", "is not an image of the catalog"));
        }
        maxBytes(errors, "statement", draft.statement(), MAX_STATEMENT_BYTES);
        maxBytes(errors, "setupScript", draft.setupScript(), scripts.maxScriptBytes());
        range(errors, "estimatedMinutes", draft.estimatedMinutes(), MIN_ESTIMATED_MINUTES, MAX_ESTIMATED_MINUTES);
        range(errors, "sessionMinutes", draft.sessionMinutes(), catalog.session().minMinutes(), catalog.session().maxMinutes());
        range(errors, "maxSubmissions", draft.maxSubmissions(), 1, MAX_SUBMISSIONS);
        BigDecimal score = draft.passScore();
        if (score != null && (score.compareTo(BigDecimal.ONE) < 0 || score.compareTo(BigDecimal.TEN) > 0 || score.stripTrailingZeros().scale() > 2)) {
            errors.add(error("passScore", "must be from 1 to 10, at most two decimals"));
        }
        if (draft.previewPorts() != null) {
            previewPorts(errors, draft.previewPorts());
        }
        if (draft.workDir() != null && !workDirOk(draft.workDir())) {
            errors.add(error("workDir", "must be an absolute path under " + HOME));
        }
        recipe(errors, recipe, imageId);
        steps(errors, draft.steps(), scripts);
        if (!errors.isEmpty()) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The lab draft is not valid", Map.of("errors", errors));
        }
    }

    /** Holds the recipe to the catalog's allow-lists and limits, naming the offending field */
    private void recipe(List<FieldValidationError> errors, LabRecipe recipe, String imageId) {
        LabEnvironmentCatalog.Recipe limits = catalog.recipe();
        List<String> packages = recipe.packages().stream().distinct().toList();
        if (packages.size() > limits.maxPackages()) {
            errors.add(error("recipe.packages", "at most " + limits.maxPackages() + " packages"));
        }
        for (int i = 0; i < recipe.packages().size(); i++) {
            if (!limits.packages().contains(recipe.packages().get(i))) {
                errors.add(error("recipe.packages[" + i + "]", "is not a package of the catalog"));
            }
        }
        Set<String> serviceIds = new HashSet<>();
        for (int i = 0; i < recipe.services().size(); i++) {
            String id = recipe.services().get(i).id();
            var service = limits.service(id);
            if (service.isEmpty()) {
                errors.add(error("recipe.services[" + i + "].id", "is not a service of the catalog"));
            } else if (imageId != null && !service.get().offeredOn(imageId)) {
                errors.add(error("recipe.services[" + i + "].id", "is not offered on the image " + imageId));
            }
            if (!serviceIds.add(id)) {
                errors.add(error("recipe.services[" + i + "].id", "repeats another service"));
            }
        }
        if (recipe.files().size() > limits.maxFiles()) {
            errors.add(error("recipe.files", "at most " + limits.maxFiles() + " files"));
        }
        Set<String> paths = new HashSet<>();
        for (int i = 0; i < recipe.files().size(); i++) {
            LabRecipe.File file = recipe.files().get(i);
            String field = "recipe.files[" + i + "]";
            if (!filePathOk(file.path())) {
                errors.add(error(field + ".path", "must be a relative path inside the work dir, without .. or empty parts"));
            } else if (!paths.add(file.path())) {
                errors.add(error(field + ".path", "repeats another file"));
            }
            if (file.content().getBytes(StandardCharsets.UTF_8).length > limits.maxFileBytes()) {
                errors.add(error(field + ".content", "at most " + (limits.maxFileBytes() / 1024) + " KB"));
            }
        }
        maxBytes(errors, "recipe.learnerScript", recipe.learnerScript(), limits.maxLearnerScriptBytes());
        app(errors, recipe.app(), limits.maxAppCommandChars());
    }

    /** A path relative to the work dir: letters, digits and . _ @ + - in parts split by /, no . or .. part, no leading / */
    static boolean filePathOk(String path) {
        if (path == null || path.isEmpty() || path.length() > 200 || !FILE_PATH.matcher(path).matches()) {
            return false;
        }
        for (String part : path.split("/")) {
            if (part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return true;
    }

    /** An absolute, normalised path that is the learner's home or inside it */
    static boolean workDirOk(String dir) {
        if (!DIR.matcher(dir).matches() || dir.length() > 200) {
            return false;
        }
        for (String part : dir.split("/")) {
            if (part.equals(".") || part.equals("..")) {
                return false;
            }
        }
        return dir.equals(HOME) || dir.startsWith(HOME + "/");
    }

    private static void steps(List<FieldValidationError> errors, List<SaveLabEnvironmentCommand.Step> steps, LabEnvironmentCatalog.Scripts scripts) {
        if (steps.size() > scripts.maxSteps()) {
            errors.add(error("steps", "at most " + scripts.maxSteps() + " steps"));
            return;
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            SaveLabEnvironmentCommand.Step s = steps.get(i);
            String field = "steps[" + i + "]";
            if (s.id() != null && !s.id().isBlank()) {
                if (!STEP_ID.matcher(s.id()).matches()) {
                    errors.add(error(field + ".id", "letters, digits, - and _, at most 36 characters"));
                } else if (!seen.add(s.id())) {
                    errors.add(error(field + ".id", "repeats another step's id"));
                }
            }
            if (s.title() != null && s.title().length() > MAX_TITLE_CHARS) {
                errors.add(error(field + ".title", "at most " + MAX_TITLE_CHARS + " characters"));
            }
            maxBytes(errors, field + ".body", s.body(), MAX_STATEMENT_BYTES);
            maxBytes(errors, field + ".checkScript", s.checkScript(), scripts.maxScriptBytes());
            maxBytes(errors, field + ".solveScript", s.solveScript(), scripts.maxScriptBytes());
            long hints = s.hints().stream().filter(h -> h != null && !h.isBlank()).count();
            if (hints > MAX_HINTS) {
                errors.add(error(field + ".hints", "at most " + MAX_HINTS + " hints"));
            }
            for (int h = 0; h < s.hints().size(); h++) {
                if (s.hints().get(h) != null && s.hints().get(h).length() > MAX_HINT_CHARS) {
                    errors.add(error(field + ".hints[" + h + "]", "at most " + MAX_HINT_CHARS + " characters"));
                }
            }
        }
    }

    /** At most {@code maxPorts}, each in range, not forbidden, not repeated, with a short label */
    private void previewPorts(List<FieldValidationError> errors, List<LabPreviewPort> ports) {
        LabEnvironmentCatalog.Preview preview = catalog.preview();
        if (ports.size() > preview.maxPorts()) {
            errors.add(error("previewPorts", "at most " + preview.maxPorts() + " ports"));
            return;
        }
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < ports.size(); i++) {
            LabPreviewPort p = ports.get(i);
            if (p == null) {
                errors.add(error("previewPorts[" + i + "]", "is missing"));
                continue;
            }
            if (p.port() < preview.minPort() || p.port() > preview.maxPort() || preview.forbiddenPorts().contains(p.port())) {
                errors.add(error("previewPorts[" + i + "].port", "must be from " + preview.minPort() + " to " + preview.maxPort() + ", not "
                        + preview.forbiddenPorts()));
            } else if (!seen.add(p.port())) {
                errors.add(error("previewPorts[" + i + "].port", "is already listed"));
            }
            if (p.label() == null || p.label().isBlank() || p.label().strip().length() > preview.maxLabelChars()) {
                errors.add(error("previewPorts[" + i + "].label", "must be 1 to " + preview.maxLabelChars() + " characters"));
            }
        }
    }

    /** The lab's own program: one line of at most the catalog's length, a plain relative dir, a port */
    private static void app(List<FieldValidationError> errors, LabRecipe.App app, int maxCommandChars) {
        if (app == null) {
            return;
        }
        if (app.command().isBlank() || app.command().length() > maxCommandChars || app.command().contains("\n") || app.command().contains("\r")) {
            errors.add(error("recipe.app.command", "must be one line of 1 to " + maxCommandChars + " characters"));
        }
        if (!app.dir().isEmpty() && (!APP_DIR.matcher(app.dir()).matches() || app.dir().startsWith("/") || app.dir().contains("..")
                || app.dir().contains("//"))) {
            errors.add(error("recipe.app.dir", "must be a relative folder of the work dir (letters, digits, . - _ /)"));
        }
        if (app.port() != null && (app.port() < 1 || app.port() > 65535)) {
            errors.add(error("recipe.app.port", "must be from 1 to 65535"));
        }
    }

    private static void range(List<FieldValidationError> errors, String field, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            errors.add(error(field, "must be from " + min + " to " + max));
        }
    }

    private static void maxBytes(List<FieldValidationError> errors, String field, String value, int max) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > max) {
            errors.add(error(field, "at most " + (max / 1024) + " KB"));
        }
    }

    private static FieldValidationError error(String field, String message) {
        return new FieldValidationError(field, message, null);
    }
}
