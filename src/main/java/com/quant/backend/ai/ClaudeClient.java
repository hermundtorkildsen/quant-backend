package com.quant.backend.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import java.util.Base64;

@Component
public class ClaudeClient {

    private static final URI ENDPOINT = URI.create("https://api.anthropic.com/v1/messages");
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private final String apiKey = System.getenv("ANTHROPIC_API_KEY");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${quant.imports.provider-timeout:40s}")
    private Duration timeout = Duration.ofSeconds(40);

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String complete(String prompt) {
        return isConfigured() ? request(buildTextRequestBody(prompt)) : null;
    }

    public String completeWithImage(String prompt, byte[] imageBytes, String mediaType) {
        if (!isConfigured()) return null;
        return request(buildImageRequestBody(prompt, imageBytes, normalizeMediaType(mediaType, imageBytes)));
    }

    private String request(String body) {
        var request = HttpRequest.newBuilder(ENDPOINT)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        var pending = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return response.statusCode() == 200 ? parseResponse(response.body()) : null;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            return null;
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private String buildTextRequestBody(String prompt) {
        return String.format(
                "{\"model\":\"claude-haiku-5-5\",\"max_tokens\":4096,\"output_config\":{\"effort\":\"low\"},\"messages\":[{\"role\":\"user\",\"content\":\"%s\"}]}",
                escapeJson(prompt)
        );
    }

    private String buildImageRequestBody(String prompt, byte[] imageBytes, String mediaType) {
        String base64Image = Base64.getEncoder().encodeToString(imageBytes);

        return String.format(
                "{\"model\":\"claude-haiku-5-5\",\"max_tokens\":4096,\"output_config\":{\"effort\":\"low\"},\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"base64\",\"media_type\":\"%s\",\"data\":\"%s\"}},{\"type\":\"text\",\"text\":\"%s\"}]}]}",
                escapeJson(mediaType),
                base64Image,
                escapeJson(prompt)
        );
    }

    private String escapeJson(String input) {
        return input.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private String normalizeMediaType(String mediaType, byte[] imageBytes) {
        String detectedMediaType = detectMediaTypeFromBytes(imageBytes);
        if (detectedMediaType != null) {
            return detectedMediaType;
        }

        if (mediaType == null || mediaType.isBlank()) {
            return "image/jpeg";
        }

        String normalized = mediaType.trim().toLowerCase();

        if (normalized.equals("image/jpg") || normalized.equals("image/pjpeg")) {
            return "image/jpeg";
        }

        if (normalized.equals("image/x-png")) {
            return "image/png";
        }

        if (normalized.equals("image/jpeg")
                || normalized.equals("image/png")
                || normalized.equals("image/gif")
                || normalized.equals("image/webp")) {
            return normalized;
        }

        return "image/jpeg";
    }

    public static String detectMediaTypeFromBytes(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length < 12) {
            return null;
        }

        if ((imageBytes[0] & 0xFF) == 0x89
                && imageBytes[1] == 0x50
                && imageBytes[2] == 0x4E
                && imageBytes[3] == 0x47
                && imageBytes[4] == 0x0D
                && imageBytes[5] == 0x0A
                && imageBytes[6] == 0x1A
                && imageBytes[7] == 0x0A) {
            return "image/png";
        }

        if ((imageBytes[0] & 0xFF) == 0xFF
                && (imageBytes[1] & 0xFF) == 0xD8
                && (imageBytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }

        if (imageBytes[0] == 'G'
                && imageBytes[1] == 'I'
                && imageBytes[2] == 'F'
                && imageBytes[3] == '8') {
            return "image/gif";
        }

        if (imageBytes[0] == 'R'
                && imageBytes[1] == 'I'
                && imageBytes[2] == 'F'
                && imageBytes[3] == 'F'
                && imageBytes[8] == 'W'
                && imageBytes[9] == 'E'
                && imageBytes[10] == 'B'
                && imageBytes[11] == 'P') {
            return "image/webp";
        }

        return null;
    }

    private String parseResponse(String responseJson) {
        try {
            JsonNode root = objectMapper.readTree(responseJson);
            String stopReason = root.path("stop_reason").asText();
            if ("max_tokens".equals(stopReason) || "refusal".equals(stopReason)
                    || "model_context_window_exceeded".equals(stopReason)) {
                return null;
            }
            JsonNode content = root.path("content");
            if (content.isArray()) {
                StringBuilder answer = new StringBuilder();
                for (JsonNode block : content) {
                    if ("text".equals(block.path("type").asText()) && block.path("text").isTextual()) {
                        answer.append(block.path("text").asText());
                    }
                }
                if (!answer.toString().isBlank()) {
                    return answer.toString();
                }
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

}
