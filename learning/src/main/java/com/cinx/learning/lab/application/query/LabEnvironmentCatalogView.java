package com.cinx.learning.lab.application.query;

import java.util.List;

/** The base machines and what a STANDARD recipe may contain: the answer of {@code GET /api/v1/courses/lab-environments}. */
public record LabEnvironmentCatalogView(List<LabEnvironmentImageView> images, Recipe recipe) {
    /** {@code packageInfo}: each package's category, one-line description and the images that already carry it */
    public record Recipe(List<String> packages, List<Service> services, Limits limits, List<Package> packageInfo) {
    }

    public record Package(String name, String category, String description, List<String> preinstalled) {
    }

    /** {@code images} is null when every image offers the service */
    /** {@code test}: what checks its configuration before labctl reloads or restarts it */
    public record Service(String id, String label, String description, List<String> images, List<String> editable, List<Integer> ports, String test) {
    }

    public record Limits(int maxPackages, int maxFiles, int maxFileBytes, int maxLearnerScriptBytes, int maxAppCommandChars) {
    }
}
