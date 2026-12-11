package com.quant.backend.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class IngredientDto {
    @jakarta.validation.constraints.PositiveOrZero
    private Double amount;

    @jakarta.validation.constraints.AssertTrue
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isFiniteAmount() { return amount == null || Double.isFinite(amount); }
    private String unit;
    private String item;
    private String notes;
    private String section;
}

