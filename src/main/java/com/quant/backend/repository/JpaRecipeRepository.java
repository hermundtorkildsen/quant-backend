package com.quant.backend.repository;

import com.quant.backend.dto.*;
import com.quant.backend.entity.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaRecipeRepository implements RecipeRepository {

    private final RecipeJpaRepository jpaRepository;

    private final EntityManager entities;

    public JpaRecipeRepository(RecipeJpaRepository jpaRepository, EntityManager entities) {
        this.entities = entities;
        this.jpaRepository = jpaRepository;
    }

    @Override
    public List<RecipeDto> findAllForUser(String userId) {
        return jpaRepository.findAllByOwnerUserId(userId).stream()
                .map(this::entityToDto)
                .toList();
    }

    @Override
    public List<String> findSourceUrlsForUser(String userId) {
        return entities.createQuery("""
                select r.metadata.sourceUrl from RecipeEntity r
                where r.ownerUserId = :owner and r.metadata.sourceUrl is not null
                """, String.class).setParameter("owner", userId).getResultList();
    }

    @Override
    public Optional<RecipeDto> findByIdForUser(String userId, String id) {
        return jpaRepository.findByIdAndOwnerUserId(id, userId)
                .map(this::entityToDto);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Optional<RecipeDto> lockForUser(String userId, String id) {
        return Optional.ofNullable(entities.find(RecipeEntity.class, id, LockModeType.PESSIMISTIC_WRITE))
                .filter(recipe -> userId.equals(recipe.getOwnerUserId()))
                .map(this::entityToDto);
    }

    @Override
    @Transactional
    public RecipeDto saveForUser(String userId, RecipeDto recipe) {

        if (recipe.getId() == null || recipe.getId().isEmpty()) {
            recipe.setId(UUID.randomUUID().toString());
        }

        RecipeEntity existing = entities.find(RecipeEntity.class, recipe.getId(), LockModeType.PESSIMISTIC_WRITE);
        if (existing != null && !userId.equals(existing.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found");
        }
        if (recipe.getMetadata() != null) {
            com.quant.backend.dto.RecipeSpecialistData.validate(recipe.getMetadata().getSpecialist());
        }
        RecipeEntity entity = dtoToEntity(recipe);
        entity.setOwnerUserId(userId);
        if (existing == null) {
            // Insert only. A concurrent creator winning this ID cannot be overwritten by merge.
            entities.persist(entity);
            return entityToDto(entity);
        }
        // Old clients do not round-trip URL-only details. Keep them when omitted.
        if (existing.getMetadata() != null && existing.getMetadata().getUrlDetails() != null) {
            if (entity.getMetadata() == null) entity.setMetadata(new RecipeMetadataEmbeddable());
            if (entity.getMetadata().getUrlDetails() == null) {
                entity.getMetadata().setUrlDetails(existing.getMetadata().getUrlDetails());
            }
        }
        // The formula and basis of an imported copy are immutable.
        if (existing.getMetadata() != null && existing.getMetadata().getSpecialist() != null) {
            if (entity.getMetadata() == null) entity.setMetadata(new RecipeMetadataEmbeddable());
            entity.getMetadata().setSpecialist(existing.getMetadata().getSpecialist());
            entity.getMetadata().setCalculatorId(existing.getMetadata().getCalculatorId());
            entity.getMetadata().setImportMethod(existing.getMetadata().getImportMethod());
        } else if (entity.getMetadata() != null && entity.getMetadata().getSpecialist() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Save specialist recipe as a new copy");
        }
        entity.setCreatedAt(existing.getCreatedAt());
        entity.setSharedFromUserId(existing.getSharedFromUserId());
        entity.setSharedFromUsername(existing.getSharedFromUsername());
        entity.setSharedOriginalRecipeId(existing.getSharedOriginalRecipeId());
        return entityToDto(entities.merge(entity));
    }

    @Override
    @Transactional
    public boolean deleteByIdForUser(String userId, String id) {
        RecipeEntity existing = entities.find(RecipeEntity.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (existing == null || !userId.equals(existing.getOwnerUserId())) return false;
        entities.remove(existing);
        return true;
    }

    @Override
    public boolean existsByIdForUser(String userId, String id) {
        return jpaRepository.existsByIdAndOwnerUserId(id, userId);
    }

    // --------------------------------------------------
    // ENTITY MAPPING
    // --------------------------------------------------

    private RecipeEntity dtoToEntity(RecipeDto dto) {
        RecipeEntity entity = new RecipeEntity();

        entity.setId(dto.getId());
        entity.setTitle(dto.getTitle());
        entity.setDescription(dto.getDescription());
        entity.setServings(dto.getServings());
        entity.setCoverImageId(dto.getCoverImageId());

        entity.setFavorite(Boolean.TRUE.equals(dto.getFavorite()));
        entity.setFavoritedAt(dto.getFavoritedAt());
        entity.setLastViewedAt(dto.getLastViewedAt());
        entity.setViewCount(dto.getViewCount() != null ? dto.getViewCount() : 0);

        entity.setPinned(Boolean.TRUE.equals(dto.getPinned()));
        entity.setPinnedAt(dto.getPinnedAt());

        entity.setCreatedAt(dto.getCreatedAt());
        entity.setUpdatedAt(dto.getUpdatedAt());

        // ------------------
        // Ingredients
        // ------------------

        if (dto.getIngredients() != null) {
            entity.setIngredients(dto.getIngredients().stream()
                    .map(ing -> new IngredientEmbeddable(
                            ing.getAmount(),
                            ing.getUnit(),
                            ing.getItem(),
                            ing.getNotes(),
                            ing.getSection()
                    ))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
        }

        // ------------------
        // Steps
        // ------------------

        if (dto.getSteps() != null) {
            entity.setSteps(dto.getSteps().stream()
                    .map(step -> new RecipeStepEmbeddable(
                            step.getStep(),
                            step.getInstruction(),
                            step.getNotes()
                    ))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new)));
        }

        // ------------------
        // Categories
        // ------------------

        if (dto.getMetadata() != null && dto.getMetadata().getCategories() != null) {
            entity.setCategories(new ArrayList<>(dto.getMetadata().getCategories()));
        }

        // ------------------
        // Metadata
        // ------------------

        if (dto.getMetadata() != null) {
            RecipeMetadataDto meta = dto.getMetadata();

            RecipeMetadataEmbeddable metadata = new RecipeMetadataEmbeddable();
            metadata.setSourceUrl(meta.getSourceUrl());
            metadata.setAuthor(meta.getAuthor());
            metadata.setLanguage(meta.getLanguage());
            metadata.setImageUrl(meta.getImageUrl());
            metadata.setCalculatorId(meta.getCalculatorId());
            metadata.setImportMethod(meta.getImportMethod());
            metadata.setUrlDetails(meta.getUrlDetails());
            metadata.setSpecialist(meta.getSpecialist());

            entity.setMetadata(metadata);
        }

        // ------------------
        // Share fields (nå sentralt mappet)
        // ------------------

        entity.setSharedFromUserId(dto.getSharedFromUserId());
        entity.setSharedFromUsername(dto.getSharedFromUsername());
        entity.setSharedOriginalRecipeId(dto.getSharedOriginalRecipeId());

        return entity;
    }

    private RecipeDto entityToDto(RecipeEntity entity) {
        RecipeDto dto = new RecipeDto();

        dto.setId(entity.getId());
        dto.setTitle(entity.getTitle());
        dto.setDescription(entity.getDescription());
        dto.setServings(entity.getServings());
        dto.setCoverImageId(entity.getCoverImageId());

        dto.setFavorite(Boolean.TRUE.equals(entity.getFavorite()));
        dto.setFavoritedAt(entity.getFavoritedAt());
        dto.setLastViewedAt(entity.getLastViewedAt());
        dto.setViewCount(entity.getViewCount() != null ? entity.getViewCount() : 0);

        dto.setPinned(Boolean.TRUE.equals(entity.getPinned()));
        dto.setPinnedAt(entity.getPinnedAt());

        dto.setCreatedAt(entity.getCreatedAt());
        dto.setUpdatedAt(entity.getUpdatedAt());

        // ------------------
        // Ingredients
        // ------------------

        if (entity.getIngredients() != null) {
            dto.setIngredients(entity.getIngredients().stream()
                    .map(ing -> new IngredientDto(
                            ing.getAmount(),
                            ing.getUnit(),
                            ing.getItem(),
                            ing.getNotes(),
                            ing.getSection()
                    ))
                    .toList());
        }

        // ------------------
        // Steps
        // ------------------

        if (entity.getSteps() != null) {
            dto.setSteps(entity.getSteps().stream()
                    .map(step -> new RecipeStepDto(
                            step.getStep(),
                            step.getInstruction(),
                            step.getNotes()
                    ))
                    .toList());
        }

        // ------------------
        // Metadata
        // ------------------

        if (entity.getMetadata() != null) {
            RecipeMetadataEmbeddable meta = entity.getMetadata();

            RecipeMetadataDto metadata = RecipeMetadataDto.builder()
                    .sourceUrl(meta.getSourceUrl())
                    .author(meta.getAuthor())
                    .language(meta.getLanguage())
                    .categories(entity.getCategories() != null
                            ? new ArrayList<>(entity.getCategories())
                            : new ArrayList<>())
                    .imageUrl(meta.getImageUrl())
                    .calculatorId(meta.getCalculatorId())
                    .importMethod(meta.getImportMethod())
                    .urlDetails(meta.getUrlDetails())
                    .specialist(meta.getSpecialist())
                    .build();

            dto.setMetadata(metadata);
        }

        // ------------------
        // Share fields
        // ------------------

        dto.setSharedFromUserId(entity.getSharedFromUserId());
        dto.setSharedFromUsername(entity.getSharedFromUsername());
        dto.setSharedOriginalRecipeId(entity.getSharedOriginalRecipeId());

        return dto;
    }

    // --------------------------------------------------
    // ADMIN (kun brukt til read)
    // --------------------------------------------------

    @Override
    public List<RecipeDto> findAllAdmin() {
        return jpaRepository.findAll().stream()
                .map(this::entityToDto)
                .toList();
    }

    @Override
    public Optional<RecipeDto> findByIdAdmin(String id) {
        return jpaRepository.findById(id)
                .map(this::entityToDto);
    }

    @Override
    public RecipeDto saveAdmin(RecipeDto recipe) {

        if (recipe.getId() == null || recipe.getId().isEmpty()) {
            throw new IllegalArgumentException("Admin save requires an existing recipe id");
        }

        var existing = jpaRepository.findById(recipe.getId());
        if (existing.isEmpty()) {
            throw new IllegalArgumentException("Admin save can only update existing recipes");
        }

        if (recipe.getMetadata() != null) {
            com.quant.backend.dto.RecipeSpecialistData.validate(recipe.getMetadata().getSpecialist());
        }
        RecipeEntity entity = dtoToEntity(recipe);

        // Bevar owner fra DB (admin skal aldri ta eierskap)
        entity.setOwnerUserId(existing.get().getOwnerUserId());

        RecipeEntity saved = jpaRepository.save(entity);
        return entityToDto(saved);
    }

    @Override
    public boolean deleteByIdAdmin(String id) {
        if (!jpaRepository.existsById(id)) return false;
        jpaRepository.deleteById(id);
        return true;
    }
}
