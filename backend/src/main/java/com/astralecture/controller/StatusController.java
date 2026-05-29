package com.astralecture.controller;

import com.astralecture.service.ResponseCacheService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * REST endpoints for monitoring and status.
 * The actual chat runs over WebSocket (/ws/chat).
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StatusController {

    private final JdbcTemplate jdbcTemplate;
    private final ResponseCacheService cacheService;

    /** Quick check that the backend and pgvector are healthy. */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status() {
        int embeddingCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM embeddings", Integer.class
        );
        return ResponseEntity.ok(Map.of(
            "status",           "ok",
            "embeddingsStored", embeddingCount,
            "cacheSize",        cacheService.size()
        ));
    }
}