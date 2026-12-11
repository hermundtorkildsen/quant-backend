package com.quant.backend.auth;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserJpaRepository extends JpaRepository<UserEntity, String> {
    Optional<UserEntity> findByEmailIgnoreCase(String email);
    boolean existsByIdAndEmailIgnoreCase(String id, String email);
    boolean existsByEmailIgnoreCase(String email);
    Optional<UserEntity> findByUsername(String username);
    boolean existsByUsername(String username);

}
