package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabSignature;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores a FUNCTION-mode signature as JSON: {"functionName", "params": [{"name", "type"}], "returnType"}. */
@Converter
class LabSignatureConverter implements AttributeConverter<LabSignature, String> {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public String convertToDatabaseColumn(LabSignature signature) {
        if (signature == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(signature);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab signature", e);
        }
    }

    @Override
    public LabSignature convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, LabSignature.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read a stored lab signature", e);
        }
    }
}
