package com.quant.backend.service;

import com.quant.backend.auth.UserJpaRepository;
import com.quant.backend.controller.RecipeShareController;
import com.quant.backend.dto.*;
import com.quant.backend.entity.RecipeShareEntity;
import com.quant.backend.repository.RecipeRepository;
import com.quant.backend.repository.RecipeShareJpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.UUID;

@Service
public class RecipeShareService {

    private final RecipeShareJpaRepository shareRepo;
    private final UserJpaRepository userRepo;
    private final RecipeRepository recipeRepository;

    public RecipeShareService(
            RecipeShareJpaRepository shareRepo,
            UserJpaRepository userRepo,
            RecipeRepository recipeRepository
    ) {
        this.shareRepo = shareRepo;
        this.userRepo = userRepo;
        this.recipeRepository = recipeRepository;
    }

    @Transactional
    public RecipeDto accept(String shareId, String userId) {

        // LOCK share-rowen for å unngå dobbel-accept (dobbelklikk / retries)
        var share = shareRepo.findForUpdate(shareId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Share not found"));

        // Idempotency: hvis allerede ACCEPTED -> returner samme importerte oppskrift
        if (share.getStatus() == RecipeShareEntity.Status.ACCEPTED) {
            if (share.getImportedRecipeId() == null) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Share already accepted, but importedRecipeId is missing"
                );
            }
            return recipeRepository.findByIdForUser(userId, share.getImportedRecipeId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Imported recipe not found"));
        }

        // Hvis ikke pending, så er den håndtert (DECLINED) -> gi tydelig feil
        if (share.getStatus() != RecipeShareEntity.Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Share is not pending");
        }

        // hent original oppskrift (fra avsender)
        var originalOpt = recipeRepository.findByIdForUser(
                share.getFromUserId(),
                share.getRecipeId()
        );

        if (originalOpt.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Original recipe no longer exists. The share cannot be accepted."
            );
        }

        var original = originalOpt.get();

        // lag kopi til mottaker (ny id)
        var copy = deepCopyRecipe(original);
        copy.setId(UUID.randomUUID().toString());

        LocalDateTime now = LocalDateTime.now();

// behold hvem den kom fra (for "Delt av ...")
        copy.setSharedFromUserId(share.getFromUserId());
        copy.setSharedFromUsername(
                userRepo.findById(share.getFromUserId()).map(u -> u.getUsername()).orElse(null)
        );
        copy.setSharedOriginalRecipeId(share.getRecipeId());

// delt oppskrift skal starte "rent" hos mottaker
        copy.setFavorite(false);
        copy.setFavoritedAt(null);
        copy.setPinned(false);
        copy.setPinnedAt(null);
        copy.setLastViewedAt(null);
        copy.setViewCount(0);
        copy.setCreatedAt(now);
        copy.setUpdatedAt(now);

        var saved = recipeRepository.saveForUser(userId, copy);

        // marker share som accepted + lagre importedRecipeId
        share.setStatus(RecipeShareEntity.Status.ACCEPTED);
        share.setHandledAt(now);
        share.setImportedRecipeId(saved.getId());
        shareRepo.save(share);

        return saved;
    }

    @Transactional
    public void decline(String shareId, String userId) {

        var share = shareRepo.findForUpdate(shareId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Share not found"));

        // Idempotency: hvis allerede DECLINED -> ok
        if (share.getStatus() == RecipeShareEntity.Status.DECLINED) {
            return;
        }

        // Hvis allerede ACCEPTED, ikke la den "declines" etterpå
        if (share.getStatus() == RecipeShareEntity.Status.ACCEPTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Share already accepted");
        }

        if (share.getStatus() != RecipeShareEntity.Status.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Share is not pending");
        }

        LocalDateTime now = LocalDateTime.now();

        share.setStatus(RecipeShareEntity.Status.DECLINED);
        share.setHandledAt(now);
        shareRepo.save(share);
    }

    private RecipeDto deepCopyRecipe(RecipeDto r) {
        var copy = new RecipeDto();
        copy.setTitle(r.getTitle());
        copy.setDescription(r.getDescription());
        copy.setServings(r.getServings());

        if (r.getIngredients() != null) {
            copy.setIngredients(r.getIngredients().stream()
                    .map(i -> new IngredientDto(
                            i.getAmount(), i.getUnit(), i.getItem(), i.getNotes(), i.getSection()
                    )).toList());
        }

        if (r.getSteps() != null) {
            copy.setSteps(r.getSteps().stream()
                    .map(s -> new RecipeStepDto(
                            s.getStep(), s.getInstruction(), s.getNotes()
                    )).toList());
        }

        if (r.getMetadata() != null) {
            var m = r.getMetadata();
            copy.setMetadata(RecipeMetadataDto.builder()
                    .sourceUrl(m.getSourceUrl())
                    .author(m.getAuthor())
                    .language(m.getLanguage())
                    .categories(m.getCategories() != null ? new ArrayList<>(m.getCategories()) : new ArrayList<>())
                    .imageUrl(m.getImageUrl())
                    .calculatorId(m.getCalculatorId())
                    .importMethod(m.getImportMethod())
                    .urlDetails(m.getUrlDetails())
                    .specialist(m.getSpecialist() == null ? null : m.getSpecialist().deepCopy())
                    .build());
        }

        return copy;
    }

    public long inboxCount(String userId) {
        return shareRepo.countByToUserIdAndStatus(userId, RecipeShareEntity.Status.PENDING);
    }

    public java.util.List<RecipeShareController.InboxShareItem> inbox(String userId) {
        var shares = shareRepo.findByToUserIdAndStatusOrderByCreatedAtDesc(
                userId, RecipeShareEntity.Status.PENDING
        );

        return shares.stream().map(s -> {
            String fromUsername = userRepo.findById(s.getFromUserId())
                    .map(u -> u.getUsername())
                    .orElse("ukjent");

            return new RecipeShareController.InboxShareItem(
                    s.getId(),
                    s.getRecipeId(),
                    fromUsername,
                    s.getMessage(),
                    s.getCreatedAt()
            );
        }).toList();
    }

}
