package com.cinx.learning.lab.api.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/** A FUNCTION-mode signature; types are the value types of the runtime catalog ("int", "int[][]", "TreeNode", ...). */
public record LabSignatureRequest(String functionName, List<Param> params, String returnType) {
    @Schema(name = "LabSignatureParamRequest")
    public record Param(String name, String type) {
    }
}
