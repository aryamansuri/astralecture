package com.astralecture.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory response cache keyed by SHA-256 hash of the normalised query.
 *
 * In production this would be Redis. For MVP, ConcurrentHashMap is sufficient
 * and eliminates redundant LLM API calls on repeated queries.
 */
@Slf4j
@Service
public class ResponseCacheService {

    // query_hash → full LLM response text
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();

    public Optional<String> get(String query) {
        String key = hash(normalise(query));
        String cached = cache.get(key);
        if (cached != null) {
            log.debug("Cache HIT for query hash {}", key.substring(0, 8));
        }
        return Optional.ofNullable(cached);
    }

    public void put(String query, String response) {
        String key = hash(normalise(query));
        cache.put(key, response);
        log.debug("Cache PUT for query hash {} (cache size={})", key.substring(0, 8), cache.size());
    }

    public int size() {
        return cache.size();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Lower-case, collapse whitespace, strip punctuation for cache key stability. */
    private String normalise(String query) {
        return query.toLowerCase().replaceAll("\\s+", " ").trim();
    }

    private String hash(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is always available in the JVM
            throw new IllegalStateException(e);
        }
    }
}