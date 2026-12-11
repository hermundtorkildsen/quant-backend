package com.quant.backend.controller;

import com.quant.backend.auth.UserJpaRepository;
import com.quant.backend.auth.UserEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.util.List;

// Offline utility only. Deliberately not registered as a web controller.
@RequestMapping("/debug")
public class DebugMaintenanceController {

    private final UserJpaRepository userRepo;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public DebugMaintenanceController(UserJpaRepository userRepo) {
        this.userRepo = userRepo;
    }
    public record UpdateUsernameRequest(String username) {}

    public record UserRow(String id, String email, String username) {}

    @PutMapping("/users/{id}/username")
    public String updateUsername(@PathVariable String id,
                                 @RequestBody UpdateUsernameRequest req) {

        UserEntity user = userRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        user.setUsername(req.username());
        userRepo.save(user);

        return "OK";
    }

    @DeleteMapping("/users/{id}")
    public String deleteUser(@PathVariable String id) {
        userRepo.deleteById(id);
        return "OK";
    }

    @GetMapping("/users")
    public List<UserRow> listUsers() {
        return userRepo.findAll().stream()
                .map(u -> new UserRow(u.getId(), u.getEmail(), u.getUsername()))
                .toList();
    }

    public record ResetPasswordRequest(String email, String newPassword) {}

    @PostMapping("/reset-password")
    public String resetPassword(@RequestBody ResetPasswordRequest req) {
        String email = req.email() == null ? "" : req.email().trim().toLowerCase();
        String newPassword = req.newPassword();

        if (email.isBlank() || newPassword == null || newPassword.length() < 10) {
            throw new IllegalArgumentException("Invalid email or password");
        }

        UserEntity user = userRepo.findByEmailIgnoreCase(email)
                .orElseThrow(() -> new IllegalArgumentException("User not found"));

        user.setPasswordHash(encoder.encode(newPassword));
        userRepo.save(user);

        return "OK";
    }
}
