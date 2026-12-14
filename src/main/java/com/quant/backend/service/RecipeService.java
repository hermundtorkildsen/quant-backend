package com.quant.backend.service;

import com.quant.backend.auth.AdminAccess;
import com.quant.backend.auth.QuantPrincipal;
import com.quant.backend.auth.UserEntity;
import com.quant.backend.auth.UserJpaRepository;
import com.quant.backend.dto.ImportRecipeRequestDto;
import com.quant.backend.dto.RecipeDto;
import com.quant.backend.dto.RecipeMetadataDto;
import com.quant.backend.entity.RecipeShareEntity;
import com.quant.backend.repository.RecipeRepository;
import com.quant.backend.repository.RecipeShareJpaRepository;
import com.quant.backend.service.RecipeParserService;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class RecipeService {

    private final RecipeRepository recipeRepository;
    private final RecipeParserService recipeParserService;
    private final RecipePageFetcher pageFetcher;
    private final RecipePageContent pageContent;
    private final AdminAccess adminAccess;
    private final UserJpaRepository userRepo;
    private final RecipeShareJpaRepository recipeShareRepo;


    public RecipeService(RecipeRepository recipeRepository,
                         RecipeParserService recipeParserService,
                         AdminAccess adminAccess,
                         UserJpaRepository userRepo,
                         RecipeShareJpaRepository recipeShareRepo,
                         RecipePageFetcher pageFetcher,
                         RecipePageContent pageContent) {
        this.recipeRepository = recipeRepository;
        this.recipeParserService = recipeParserService;
        this.adminAccess = adminAccess;
        this.userRepo = userRepo;
        this.recipeShareRepo = recipeShareRepo;
        this.pageFetcher = pageFetcher;
        this.pageContent = pageContent;
    }

    // ------------------------
    // READ (admin kan lese alt)
    // ------------------------

    public List<RecipeDto> getAllRecipes() {
        if (isAdmin()) return recipeRepository.findAllAdmin();
        return recipeRepository.findAllForUser(currentUserId());
    }

    public Optional<RecipeDto> getRecipeById(String id) {
        if (isAdmin()) return recipeRepository.findByIdAdmin(id);
        return recipeRepository.findByIdForUser(currentUserId(), id);
    }

    // ------------------------------------
    // WRITE (admin er read-only, alltid 403)
    // ------------------------------------

    @Transactional
    public RecipeDto saveRecipe(RecipeDto recipe) {
        ensureAdminReadOnly();

        LocalDateTime now = LocalDateTime.now();

        // createdAt settes kun første gang (for eksisterende rader kan den være null i starten)
        if (recipe.getCreatedAt() == null) {
            recipe.setCreatedAt(now);
        }

        // Older clients omit the cover ID and can send stale reading statistics.
        if (recipe.getId() != null && !recipe.getId().isBlank()) {
            recipeRepository.lockForUser(currentUserId(), recipe.getId()).ifPresent(current -> {
                if (recipe.getCoverImageId() == null) recipe.setCoverImageId(current.getCoverImageId());
                recipe.setLastViewedAt(current.getLastViewedAt());
                recipe.setViewCount(current.getViewCount());
            });
        }

        // Only share acceptance may establish provenance. Updates preserve the database values.
        recipe.setSharedFromUserId(null);
        recipe.setSharedFromUsername(null);
        recipe.setSharedOriginalRecipeId(null);

        // updatedAt settes alltid ved ekte "save/edit"
        recipe.setUpdatedAt(now);

        return recipeRepository.saveForUser(currentUserId(), recipe);
    }

    public boolean deleteRecipe(String id) {
        ensureAdminReadOnly();
        return recipeRepository.deleteByIdForUser(currentUserId(), id);
    }

    @Transactional
    public void shareRecipe(String recipeId, String toUsername, String message) {
        ensureAdminReadOnly();

        final String fromUserId = currentUserId();

        // 1) finn original (må eies av avsender)
        final RecipeDto original = recipeRepository
                .lockForUser(fromUserId, recipeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));

        // 2) finn mottaker
        if (toUsername == null || toUsername.isBlank() || (message != null && message.length() > 2000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid share");
        }
        final UserEntity receiver = userRepo.findByUsername(toUsername.trim().toLowerCase(java.util.Locale.ROOT))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

        if (receiver.getId().equals(fromUserId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot share recipe with yourself");
        }

        boolean alreadyPending = recipeShareRepo.existsByRecipeIdAndFromUserIdAndToUserIdAndStatus(
                original.getId(),
                fromUserId,
                receiver.getId(),
                RecipeShareEntity.Status.PENDING
        );

        if (alreadyPending) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Recipe is already shared with this user");
        }

        // 3) opprett share (PENDING)
        final RecipeShareEntity share = new RecipeShareEntity();
        share.setId(UUID.randomUUID().toString());
        share.setRecipeId(original.getId());
        share.setFromUserId(fromUserId);
        share.setToUserId(receiver.getId());
        share.setMessage(message == null || message.trim().isEmpty() ? null : message.trim());
        share.setStatus(RecipeShareEntity.Status.PENDING);
        LocalDateTime now = LocalDateTime.now();

        share.setCreatedAt(now);
        share.setHandledAt(null);

        recipeShareRepo.save(share);
    }

    @Transactional
    public RecipeDto markViewed(String recipeId) {
        ensureAdminReadOnly();

        final String userId = currentUserId();

        RecipeDto recipe = recipeRepository.lockForUser(userId, recipeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));

        recipe.setLastViewedAt(LocalDateTime.now());
        Integer vc = recipe.getViewCount() != null ? recipe.getViewCount() : 0;
        recipe.setViewCount(vc + 1);

        return recipeRepository.saveForUser(userId, recipe);
    }

    @Transactional
    public RecipeDto setFavorite(String recipeId, boolean favorite) {
        ensureAdminReadOnly();

        final String userId = currentUserId();

        RecipeDto recipe = recipeRepository.lockForUser(userId, recipeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));

        recipe.setFavorite(favorite);
        recipe.setFavoritedAt(favorite ? LocalDateTime.now() : null);

        return recipeRepository.saveForUser(userId, recipe);
    }

    @Transactional
    public RecipeDto setPinned(String recipeId, boolean pinned) {
        ensureAdminReadOnly();

        final String userId = currentUserId();

        RecipeDto recipe = recipeRepository.lockForUser(userId, recipeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));

        recipe.setPinned(pinned);
        recipe.setPinnedAt(pinned ? LocalDateTime.now() : null);

        return recipeRepository.saveForUser(userId, recipe);
    }

    @Transactional
    public RecipeDto setCoverImage(String recipeId, String coverImageId) {
        ensureAdminReadOnly();

        String normalized = (coverImageId != null && !coverImageId.trim().isEmpty())
                ? coverImageId.trim()
                : null;

        final String userId = currentUserId();

        RecipeDto recipe = recipeRepository.lockForUser(userId, recipeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));

        recipe.setCoverImageId(normalized);
        return recipeRepository.saveForUser(userId, recipe);
    }

    // ------------------------
    // IMPORT (ingen lagring her)
    // ------------------------

    public RecipeDto importRecipeFromText(ImportRecipeRequestDto request) {
        String text = request.getText();
        if (text == null || text.isBlank() || text.length() > 50000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid recipe text");
        }
        return preview(recipeParserService.parseToRecipe(text, RecipeSourceUrl.validate(request.getSourceUrl())));
    }

    public RecipeDto importRecipeFromImage(MultipartFile image) {
        return preview(recipeParserService.parseImageToRecipe(image));
    }

    public RecipeDto importRecipeFromFile(MultipartFile file) {
        return preview(recipeParserService.parseFileToRecipe(file));
    }

    public RecipeDto importRecipeFromUrl(String url) {
        ensureAdminReadOnly();
        var source = RecipeUrlPolicy.validate(url);
        String userId = currentUserId();
        ensureUniqueSource(userId, source.toASCIIString());
        var page = pageFetcher.fetch(source);
        String finalSource = page.url().toASCIIString();
        if (!source.equals(page.url())) ensureUniqueSource(userId, finalSource);
        var recipe = recipeParserService.parseToRecipe(pageContent.extract(page), finalSource);
        if (recipe == null || recipe.getSteps() == null || recipe.getSteps().isEmpty()) {
            throw UrlImportException.notRecipe();
        }
        recipe.getMetadata().setImportMethod("url");
        return preview(recipe);
    }

    @Transactional
    public RecipeDto confirmUrlImport(RecipeDto recipe) {
        ensureAdminReadOnly();
        if (recipe.getMetadata() == null) throw UrlImportException.invalid();
        String source = RecipeUrlPolicy.validate(recipe.getMetadata().getSourceUrl()).toASCIIString();
        // Serialize confirmations per owner so two simultaneous confirmations cannot
        // save the same source twice. Other accounts are independent.
        String userId = currentUserId();
        userRepo.lockForRecipeImport(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        ensureUniqueSource(userId, source);
        recipe.setId(null);
        recipe.getMetadata().setSourceUrl(source);
        recipe.getMetadata().setImportMethod("url");
        return saveRecipe(recipe);
    }

    private void ensureUniqueSource(String userId, String source) {
        if (recipeRepository.findSourceUrlsForUser(userId).stream()
                .map(RecipeUrlPolicy::sourceKey).anyMatch(source::equals)) {
            throw UrlImportException.duplicate();
        }
    }

    private RecipeDto preview(RecipeDto draft) {
        if (draft == null || draft.getTitle() == null || draft.getTitle().isBlank()
                || draft.getIngredients() == null || draft.getIngredients().isEmpty()
                || draft.getIngredients().stream().anyMatch(i -> i == null || i.getItem() == null
                    || i.getItem().isBlank() || (i.getAmount() != null &&
                    (!Double.isFinite(i.getAmount()) || i.getAmount() < 0)))
                || draft.getSteps() == null || draft.getSteps().stream().anyMatch(step ->
                    step == null || step.getInstruction() == null || step.getInstruction().isBlank())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Check recipe input");
        }
        // The parser supplies content only, never an existing database identity.
        int index = 1;
        for (var step : draft.getSteps()) step.setStep(index++);
        return RecipeDto.builder().id(UUID.randomUUID().toString())
                .title(draft.getTitle()).description(draft.getDescription()).servings(draft.getServings())
                .ingredients(draft.getIngredients()).steps(draft.getSteps()).metadata(draft.getMetadata()).build();
    }

    private void ensureAdminReadOnly() {
        if (isAdmin()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin is read-only");
        }
    }

    private String currentUserId() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null) {
            throw new IllegalArgumentException("Not authenticated");
        }
        Object p = auth.getPrincipal();
        if (p instanceof QuantPrincipal qp) {
            return qp.userId();
        }
        throw new IllegalArgumentException("Not authenticated");
    }

    private boolean isAdmin() {
        return adminAccess.isAdminEmail(currentUserEmail());
    }

    private String currentUserEmail() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getPrincipal() == null) return null;
        Object p = auth.getPrincipal();
        if (p instanceof QuantPrincipal qp) return qp.email();
        return null;
    }
}