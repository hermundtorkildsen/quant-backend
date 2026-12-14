package com.quant.backend.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Source facts that do not belong in the serving count or mandatory step list. */
public record UrlRecipeDetails(
        @Size(max = 8) List<@NotBlank @Size(max = 500) String> yields,
        @Size(max = 30) List<@NotBlank @Size(max = 2000) String> notes,
        @Size(max = 30) List<@NotBlank @Size(max = 1000) String> warnings,
        @Size(max = 20) List<@NotNull @Valid Method> alternatives) {
    public record Method(@NotBlank @Size(max = 250) String title,
                         @NotNull @Size(min = 1, max = 40) List<@NotBlank @Size(max = 4000) String> steps) {}
}
