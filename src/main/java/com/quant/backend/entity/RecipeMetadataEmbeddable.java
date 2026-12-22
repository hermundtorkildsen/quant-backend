package com.quant.backend.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Embeddable
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RecipeMetadataEmbeddable {
    @Column(name = "metadata_source_url")
    private String sourceUrl;
    
    @Column(name = "metadata_author")
    private String author;
    
    @Column(name = "metadata_language")
    private String language;
    
    @Column(name = "metadata_image_url")
    private String imageUrl;
    
    @Column(name = "metadata_calculator_id")
    private String calculatorId;
    
    @Column(name = "metadata_import_method")
    private String importMethod;

    @Column(name = "url_recipe_details", columnDefinition = "TEXT")
    @jakarta.persistence.Convert(converter = UrlRecipeDetailsConverter.class)
    private com.quant.backend.dto.UrlRecipeDetails urlDetails;

    @Column(name = "specialist_recipe_data", columnDefinition = "TEXT")
    @jakarta.persistence.Convert(converter = RecipeSpecialistConverter.class)
    private com.fasterxml.jackson.databind.JsonNode specialist;
}

