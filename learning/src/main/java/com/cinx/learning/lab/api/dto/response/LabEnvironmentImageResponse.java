package com.cinx.learning.lab.api.dto.response;

import java.util.List;

/** {@code GET /api/v1/courses/lab-environments}: a base machine with its size and the hosts its proxy allows (the web's {@code LabEnvironmentImage}). */
public record LabEnvironmentImageResponse(String id, String label, List<String> tools, List<String> egress, int cpus, int memoryMb, int diskMb) {
}
