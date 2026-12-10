package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** {@code GET /api/v1/courses/lab-environments}: the base machines and what a STANDARD recipe may contain (the web's {@code LabEnvironmentCatalog}). */
public record LabEnvironmentCatalogResponse(List<LabEnvironmentImageResponse> images, Recipe recipe) {

    @Schema(name = "LabRecipeCatalog")
    public record Recipe(List<String> packages, List<Service> services, Limits limits, List<Package> packageInfo) {
    }

    @Schema(name = "LabRecipeCatalogPackage")
    public record Package(String name, String category, String description, List<String> preinstalled) {
    }

    /** {@code images} is null when every image offers the service */
    @Schema(name = "LabRecipeCatalogService")
    public record Service(String id, String label, String description, List<String> images, List<String> editable, List<Integer> ports, String test) {
    }

    @Schema(name = "LabRecipeCatalogLimits")
    public record Limits(int maxPackages, int maxFiles, int maxFileBytes, int maxLearnerScriptBytes, int maxAppCommandChars) {
    }
}
