package com.coffeeshop.service;

import com.coffeeshop.api.error.ApiException;
import com.coffeeshop.domain.PaymentOutcome;
import com.coffeeshop.repository.IdempotencyRepository;
import com.coffeeshop.repository.IdempotencyRepository.IdempotencyRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class IdempotencyService {

    public static final String CREATE_ORDER_SCOPE = "CREATE_ORDER";

    private final IdempotencyRepository repository;
    private final ObjectMapper objectMapper;

    public IdempotencyService(IdempotencyRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public void validateKey(String key) {
        if (key == null || key.isBlank() || key.length() < 8 || key.length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must contain between 8 and 128 characters.");
        }
    }

    public String createFingerprint(String customerName, Map<String, Integer> quantities) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("customerName", customerName);
        List<Map<String, Object>> items = new TreeMap<>(quantities).entrySet().stream()
                .map(entry -> {
                    Map<String, Object> line = new LinkedHashMap<>();
                    line.put("itemId", entry.getKey());
                    line.put("quantity", entry.getValue());
                    return line;
                })
                .toList();
        canonical.put("items", items);
        return sha256(toJson(canonical));
    }

    public String paymentFingerprint(UUID orderId, PaymentOutcome outcome) {
        return sha256(orderId + "|" + outcome.name());
    }

    public String paymentScope(UUID orderId) {
        return "PAYMENT:" + orderId;
    }

    public Optional<IdempotencyRecord> find(String scope, String key) {
        return repository.find(scope, key);
    }

    public CachedResponse replay(IdempotencyRecord record, String fingerprint) {
        if (!record.requestHash().equals(fingerprint)) {
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                    "Key has already been used with a different request body.");
        }
        return new CachedResponse(record.responseStatus(), record.responseBody());
    }

    public String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialise domain response", ex);
        }
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}
