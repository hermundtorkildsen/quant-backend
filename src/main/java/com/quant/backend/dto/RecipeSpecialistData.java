package com.quant.backend.dto;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

/** Clients validate recipe-specific meaning. The server validates extension shape and size. */
public final class RecipeSpecialistData {
    private RecipeSpecialistData() {}

    public static void validate(JsonNode value) {
        if (value == null) return;
        if (!value.isObject()
                || !identifier(value.path("schema"))
                || !value.path("version").isInt()
                || value.path("version").intValue() < 1
                || !value.path("data").isObject()
                || !value.path("basis").isObject()) invalid();
        bounded(value, 0, 14000);
        if (value.toString().getBytes(StandardCharsets.UTF_8).length > 192 * 1024) invalid();
    }

    private static boolean identifier(JsonNode node) {
        return node.isTextual() && node.textValue().length() <= 80
                && node.textValue().matches("[a-z0-9][a-z0-9._-]*");
    }

    private static int bounded(JsonNode node, int depth, int remaining) {
        if (depth > 24 || --remaining < 0) invalid();
        if (node.isTextual() && node.textValue().length() > 8000) invalid();
        if (node.isFloatingPointNumber() && !Double.isFinite(node.doubleValue())) invalid();
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (field.getKey().length() > 120) invalid();
                remaining = bounded(field.getValue(), depth + 1, remaining);
            }
        } else if (node.isArray()) {
            for (JsonNode child : node) remaining = bounded(child, depth + 1, remaining);
        }
        return remaining;
    }

    private static void invalid() {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid specialist recipe");
    }
}
