package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** An ENVIRONMENT's recipe (the web's {@code LabRecipe}); empty lists and an empty string when unused. */
public record LabRecipeResponse(List<String> packages, List<Service> services, List<File> files, String learnerScript, App app) {

    @Schema(name = "LabRecipeServiceResponse")
    public record Service(String id, boolean learnerEditable, boolean boot, boolean learnerRestarts) {
    }

    @Schema(name = "LabRecipeAppResponse")
    public record App(String command, String dir, Integer port) {
    }

    @Schema(name = "LabRecipeFileResponse")
    public record File(String path, String content, boolean executable) {
    }
}
