package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabPreviewPort;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.ArrayList;
import java.util.List;

/** Stores an ENVIRONMENT draft's preview ports as a JSON array; no ports is stored as null and a null column reads as none. */
@Converter
class LabPreviewPortsConverter implements AttributeConverter<List<LabPreviewPort>, String> {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<LabPreviewPort>> TYPE = new TypeReference<>() {
    };

    @Override
    public String convertToDatabaseColumn(List<LabPreviewPort> ports) {
        if (ports == null || ports.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(ports);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write lab preview ports", e);
        }
    }

    @Override
    public List<LabPreviewPort> convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(JSON.readValue(json, TYPE));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read stored lab preview ports", e);
        }
    }
}
