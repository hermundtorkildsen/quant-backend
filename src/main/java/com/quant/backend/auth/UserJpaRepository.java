package com.quant.backend.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserJpaRepository extends JpaRepository<UserEntity, String> {
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select u from UserEntity u where u.id = :id")
    Optional<UserEntity> lockForRecipeImport(@org.springframework.data.repository.query.Param("id") String id);

    Optional<UserEntity> findByEmailIgnoreCase(String email);
    boolean existsByIdAndEmailIgnoreCase(String id, String email);
    boolean existsByEmailIgnoreCase(String email);
    Optional<UserEntity> findByUsername(String username);
    boolean existsByUsername(String username);

}
