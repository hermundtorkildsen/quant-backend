package com.quant.backend.entity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.quant.backend.dto.UrlRecipeDetails;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class UrlRecipeDetailsConverter implements AttributeConverter<UrlRecipeDetails, String> {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public String convertToDatabaseColumn(UrlRecipeDetails value) {
        if (value == null) return null;
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid URL recipe details", e);
        }
    }

    @Override
    public UrlRecipeDetails convertToEntityAttribute(String value) {
        if (value == null) return null;
        try {
            return JSON.readValue(value, UrlRecipeDetails.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid stored URL recipe details", e);
        }
    }
}
