package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.domain.LabRecipe;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Stores an ENVIRONMENT draft's recipe as JSON; an empty recipe is stored as null and a null column reads as the empty recipe. */
@Converter
class LabRecipeConverter implements AttributeConverter<LabRecipe, String> {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public String convertToDatabaseColumn(LabRecipe recipe) {
        if (recipe == null || recipe.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(recipe);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab recipe", e);
        }
    }

    @Override
    public LabRecipe convertToEntityAttribute(String json) {
        if (json == null || json.isBlank()) {
            return LabRecipe.EMPTY;
        }
        try {
            return JSON.readValue(json, LabRecipe.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read a stored lab recipe", e);
        }
    }
}
