package com.quant.backend;

import org.springframework.web.bind.annotation.GetMapping;

import java.time.Instant;

// Offline utility only. Deliberately not registered as a web controller.
public class DebugPingController {

    @GetMapping("/debug/ping")
    public String ping() {
        return "pong " + Instant.now().toString();
    }
}