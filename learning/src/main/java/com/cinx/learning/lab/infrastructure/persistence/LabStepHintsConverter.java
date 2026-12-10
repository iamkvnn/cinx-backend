package com.cinx.learning.lab.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.ArrayList;
import java.util.List;

/** A task's hints as a JSON array of strings, the text `LabStepRow.hints` holds. */
@Converter
class LabStepHintsConverter implements AttributeConverter<List<String>, String> {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<String>> HINTS = new TypeReference<>() {
    };

    static String write(List<String> hints) {
        return new LabStepHintsConverter().convertToDatabaseColumn(hints);
    }

    static List<String> read(String json) {
        return new LabStepHintsConverter().convertToEntityAttribute(json);
    }

    @Override
    public String convertToDatabaseColumn(List<String> hints) {
        try {
            return JSON.writeValueAsString(hints == null ? List.of() : hints);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write task hints", e);
        }
    }

    @Override
    public List<String> convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return new ArrayList<>(JSON.readValue(json, HINTS));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read stored task hints", e);
        }
    }
}
