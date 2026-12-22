package com.quant.backend.controller;

import com.quant.backend.dto.ImportRecipeRequestDto;
import com.quant.backend.dto.RecipeCoverImageRequest;
import com.quant.backend.dto.RecipeDto;
import com.quant.backend.dto.RecipeFavoriteRequest;
import com.quant.backend.dto.RecipePinRequest;

import com.quant.backend.service.RecipeService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api/recipes")
public class RecipeController {

    private final RecipeService recipeService;

    public RecipeController(RecipeService recipeService) {
        this.recipeService = recipeService;
    }

    @GetMapping
    public List<RecipeDto> getAllRecipes() {
        return recipeService.getAllRecipes();
    }

    @GetMapping("/{id}")
    public ResponseEntity<RecipeDto> getRecipeById(@PathVariable String id) {
        return recipeService.getRecipeById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping
    public ResponseEntity<RecipeDto> saveRecipe(@Valid @RequestBody RecipeDto recipeDto) {
        RecipeDto saved = recipeService.saveRecipe(recipeDto);
        return ResponseEntity.ok(saved);
    }

    // An older API has no save route for exchanges and cannot silently drop the extension.
    @PostMapping("/exchange")
    public ResponseEntity<RecipeDto> saveExchangedRecipe(@Valid @RequestBody RecipeDto dto) {
        if (dto.getMetadata() == null || dto.getMetadata().getSpecialist() == null) {
            return ResponseEntity.badRequest().build();
        }
        return saveRecipe(dto);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteRecipe(@PathVariable String id) {
        boolean deleted = recipeService.deleteRecipe(id);
        if (deleted) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.notFound().build();
    }

    @PostMapping("/import-text")
    public ResponseEntity<RecipeDto> importRecipeFromText(@RequestBody ImportRecipeRequestDto request) {
        RecipeDto recipe = recipeService.importRecipeFromText(request);
        return ResponseEntity.ok(recipe);
    }

    public record UrlImportRequest(String url) {}

    @PostMapping(value = "/import-url", params = "!candidates")
    public RecipeDto importRecipeFromUrl(@RequestBody UrlImportRequest request) {
        return recipeService.importRecipeFromUrl(request.url());
    }

    @PostMapping(value = "/import-url", params = "candidates")
    public List<RecipeDto> importUrlCandidates(@RequestBody UrlImportRequest request) {
        return recipeService.importUrlCandidates(request.url());
    }

    @PostMapping("/import-url/confirm")
    public RecipeDto confirmUrlImport(@Valid @RequestBody RecipeDto recipe) {
        return recipeService.confirmUrlImport(recipe);
    }

    @PostMapping(value = "/import-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<RecipeDto> importRecipeFromImage(@RequestPart("image") MultipartFile image) {
        RecipeDto recipe = recipeService.importRecipeFromImage(image);
        return ResponseEntity.ok(recipe);
    }

    @PostMapping("/import-file")
    public ResponseEntity<RecipeDto> importRecipeFromFile(
            @RequestParam("file") MultipartFile file
    ) {
        RecipeDto recipe = recipeService.importRecipeFromFile(file);

        if (recipe == null) {
            return ResponseEntity.badRequest().build();
        }

        return ResponseEntity.ok(recipe);
    }

    public record ShareRecipeRequest(String toUsername, String message) {}

    @PostMapping("/{id}/share")
    public ResponseEntity<Void> shareRecipe(
            @PathVariable String id,
            @RequestBody ShareRecipeRequest req
    ) {
        recipeService.shareRecipe(id, req.toUsername(), req.message());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{id}/view")
    public RecipeDto markViewed(@PathVariable String id) {
        return recipeService.markViewed(id);
    }

    @PutMapping("/{id}/favorite")
    public RecipeDto setFavorite(@PathVariable String id, @RequestBody RecipeFavoriteRequest req) {
        return recipeService.setFavorite(id, req.isFavorite());
    }

    @PutMapping("/{id}/pin")
    public RecipeDto setPinned(@PathVariable String id, @RequestBody RecipePinRequest req) {
        return recipeService.setPinned(id, req.isPinned());
    }

    @PutMapping("/{id}/cover-image")
    public RecipeDto setCoverImage(@PathVariable String id, @RequestBody RecipeCoverImageRequest req) {
        return recipeService.setCoverImage(id, req.getCoverImageId());
    }



}

