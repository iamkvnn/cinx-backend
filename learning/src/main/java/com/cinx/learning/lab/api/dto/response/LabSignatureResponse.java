package com.cinx.learning.lab.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record LabSignatureResponse(String functionName, List<Param> params, String returnType) {
    @Schema(name = "LabSignatureParam")
    public record Param(String name, String type) {
    }
}
