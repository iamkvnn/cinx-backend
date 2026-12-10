package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabRunResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores an attempt's runner result as JSON. */
@Converter
class LabRunResultConverter implements AttributeConverter<LabRunResult, String> {
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Override
    public String convertToDatabaseColumn(LabRunResult result) {
        if (result == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(result);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab run result", e);
        }
    }

    @Override
    public LabRunResult convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, LabRunResult.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read a stored lab run result", e);
        }
    }
}
