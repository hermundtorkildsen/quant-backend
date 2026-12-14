package com.quant.backend.auth;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.LinkedHashMap;
import java.util.Map;

@ControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleConflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "conflict", "message", "Unable to save these values"));
    }

    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleMalformedBody() {
        return ResponseEntity.badRequest().body(Map.of("error", "bad_request", "message", "Invalid request"));
    }

    @ExceptionHandler(com.quant.backend.service.UrlImportException.class)
    public ResponseEntity<Map<String, String>> handleUrlImport(
            com.quant.backend.service.UrlImportException error) {
        return ResponseEntity.status(error.getStatusCode())
                .body(Map.of("error", error.code()));
    }

    @ExceptionHandler(com.quant.backend.service.DocumentImportException.class)
    public ResponseEntity<Map<String, String>> handleDocumentLimit(
            com.quant.backend.service.DocumentImportException error) {
        return ResponseEntity.status(error.getStatusCode())
                .body(Map.of("error", error.code(), "message", error.getReason()));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, String>> handleOversizeUpload() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("error", "import_too_large", "message", "Filen er for stor. Maks 5 MB."));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of(
                        "error", "bad_request",
                        "message", switch (String.valueOf(ex.getMessage())) {
                            case "Invalid credentials", "Invalid username", "Invalid email or password",
                                    "Username already taken", "Email already in use",
                                    "Username can only contain letters, numbers and underscore" -> ex.getMessage();
                            default -> "Invalid request";
                        }
                ));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(fe.getField(), fe.getDefaultMessage());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "validation_error");
        body.put("message", "Validation failed");
        body.put("details", fieldErrors);

        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

}
