package com.cinx.learning.lab.application.query;

import java.util.List;

/** A base machine of the catalog with its size and the hosts its proxy allows (the web's {@code LabEnvironmentImage}). */
public record LabEnvironmentImageView(String id, String label, List<String> tools, List<String> egress, int cpus, int memoryMb, int diskMb) {
}
