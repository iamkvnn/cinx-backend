package com.cinx.learning.lab.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * How a STANDARD machine is prepared, picked from the catalog's allow-lists: apt packages, services the supervisor runs,
 * files written into the work dir, a bash script run as {@code learner}, and the lab's own program ({@code app}, run as
 * {@code learner} at boot). The runner applies it with its own trusted script.
 */
public record LabRecipe(List<String> packages, List<Service> services, List<File> files, String learnerScript, App app) {
    public static final LabRecipe EMPTY = new LabRecipe(List.of(), List.of(), List.of(), "", null);

    public LabRecipe {
        packages = packages == null ? List.of() : List.copyOf(packages);
        services = services == null ? List.of() : List.copyOf(services);
        files = files == null ? List.of() : List.copyOf(files);
        learnerScript = learnerScript == null ? "" : learnerScript;
    }

    public LabRecipe(List<String> packages, List<Service> services, List<File> files, String learnerScript) {
        this(packages, services, files, learnerScript, null);
    }

    /**
     * {@code learnerEditable}: the learner may edit the service's catalog {@code editable} paths; {@code boot}: the supervisor
     * starts it with the machine; {@code learnerRestarts}: the learner may reload or restart it with labctl.
     */
    public record Service(String id, boolean learnerEditable, boolean boot, boolean learnerRestarts) {
        public Service(String id, boolean learnerEditable) {
            this(id, learnerEditable, true, true);
        }

        /** Reads a stored recipe; one stored before phase E has no boot or learnerRestarts, which both meant true. */
        @JsonCreator
        static Service read(@JsonProperty("id") String id, @JsonProperty("learnerEditable") boolean learnerEditable,
                            @JsonProperty("boot") Boolean boot, @JsonProperty("learnerRestarts") Boolean learnerRestarts) {
            return new Service(id, learnerEditable, boot == null || boot, learnerRestarts == null || learnerRestarts);
        }
    }

    /** {@code path} is relative to the work dir. */
    public record File(String path, String content, boolean executable) {
        public File {
            content = content == null ? "" : content;
        }
    }

    /** The lab's own program: {@code command} run from {@code dir} (relative to the work dir) as learner; {@code port} may be previewed. */
    public record App(String command, String dir, Integer port) {
        public App {
            command = command == null ? "" : command.strip();
            dir = dir == null ? "" : dir.strip().replaceAll("(?<!/)/++$", "");
        }
    }

    @JsonIgnore
    public boolean isEmpty() {
        return packages.isEmpty() && services.isEmpty() && files.isEmpty() && learnerScript.isBlank() && app == null;
    }
}
