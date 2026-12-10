package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabCheck;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores a release's check as JSON. */
@Converter
class LabCheckConverter implements AttributeConverter<LabCheck, String> {
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Override
    public String convertToDatabaseColumn(LabCheck check) {
        if (check == null) {
            return null;
        }
        try {
            return JSON.writeValueAsString(check);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab check", e);
        }
    }

    @Override
    public LabCheck convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, LabCheck.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read a stored lab check", e);
        }
    }
}
