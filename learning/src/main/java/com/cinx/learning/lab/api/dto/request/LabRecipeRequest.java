package com.cinx.learning.lab.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** An ENVIRONMENT's recipe in a draft save; the service holds it to the catalog's allow-lists and limits. */
public record LabRecipeRequest(List<String> packages, List<Service> services, List<File> files, String learnerScript, App app) {

    public LabRecipeRequest(List<String> packages, List<Service> services, List<File> files, String learnerScript) {
        this(packages, services, files, learnerScript, null);
    }

    /** {@code learnerEditable}, {@code boot} and {@code learnerRestarts} default to true when omitted */
    @Schema(name = "LabRecipeServiceRequest")
    public record Service(String id, Boolean learnerEditable, Boolean boot, Boolean learnerRestarts) {
        public Service(String id, Boolean learnerEditable) {
            this(id, learnerEditable, null, null);
        }
    }

    /** The lab's own program, run as learner at boot; null removes it */
    @Schema(name = "LabRecipeAppRequest")
    public record App(String command, String dir, Integer port) {
    }

    @Schema(name = "LabRecipeFileRequest")
    public record File(String path, String content, boolean executable) {
    }
}
