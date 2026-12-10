package com.cinx.learning.lab.domain;

import java.util.List;

/** A base machine from {@code contracts/labs/cinx-lab-environments.yaml}. */
public record LabEnvironment(String id, String label, String image, List<String> tools, List<String> services) {
    public LabEnvironment {
        tools = tools == null ? List.of() : List.copyOf(tools);
        services = services == null ? List.of() : List.copyOf(services);
    }
}
