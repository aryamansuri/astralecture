package com.astralecture.service;

import com.astralecture.config.OpenAiProperties;
import com.astralecture.model.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Handles query embedding and pgvector similarity search.
 *
 * Pipeline:
 *   1. Send query text to OpenAI Embeddings API → get float[1536]
 *   2. Execute pgvector cosine similarity search (SELECT ... <=> ?)
 *   3. Return top-K chunks above similarity threshold
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EmbeddingService {

    private final WebClient openAiWebClient;
    private final OpenAiProperties openAiProperties;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    @Value("${rag.top-k:5}")
    private int topK;

    @Value("${rag.similarity-threshold:0.0}")
    private double similarityThreshold;

    /**
     * Embed a query string and retrieve the top-K most similar chunks from pgvector.
     */
    public List<RetrievedChunk> retrieveRelevantChunks(String query) {
        log.debug("Embedding query: '{}'", query);

        // 1. Embed the query
        float[] queryVector = embedText(query);
        log.debug("Got embedding vector (dim={})", queryVector.length);

        // 2. Similarity search in pgvector using <=> (cosine distance)
        return similaritySearch(queryVector);
    }

    /**
     * Call OpenAI Embeddings API and return the vector.
     */
    public float[] embedText(String text) {
        ObjectNode requestBody = objectMapper.createObjectNode();
        requestBody.put("model", openAiProperties.getEmbeddingModel());
        requestBody.put("input", text);

        try {
            JsonNode response = openAiWebClient.post()
                .uri("/embeddings")
                .bodyValue(requestBody)
                .retrieve()
                .bodyToMono(JsonNode.class)
                .block();

            JsonNode embeddingArray = response
                .path("data")
                .path(0)
                .path("embedding");

            float[] vector = new float[embeddingArray.size()];
            for (int i = 0; i < embeddingArray.size(); i++) {
                vector[i] = (float) embeddingArray.get(i).asDouble();
            }
            return vector;

        } catch (Exception e) {
            log.error("Failed to embed text", e);
            throw new RuntimeException("Embedding API call failed: " + e.getMessage(), e);
        }
    }

    /**
     * Run cosine similarity search against pgvector.
     *
     * SQL: 1 - (embedding <=> ?::vector) gives cosine similarity (higher = more similar).
     * The <=> operator computes cosine distance; subtracting from 1 converts to similarity.
     */
    private List<RetrievedChunk> similaritySearch(float[] queryVector) {
        // Format vector as pgvector literal: '[0.1, 0.2, ...]'
        String vectorLiteral = Arrays.stream(toDoubleArray(queryVector))
            .mapToObj(Double::toString)
            .collect(Collectors.joining(",", "[", "]"));

        String sql = """
            SELECT
                chunk_id,
                source,
                body_name,
                content,
                1 - (embedding <=> ?::vector) AS similarity_score
            FROM embeddings
            WHERE 1 - (embedding <=> ?::vector) >= ?
            ORDER BY embedding <=> ?::vector
            LIMIT ?
            """;

        log.debug("Executing pgvector similarity search (top_k={}, threshold={})", topK, similarityThreshold);

        List<RetrievedChunk> chunks = jdbcTemplate.query(
            sql,
            (rs, rowNum) -> RetrievedChunk.builder()
                .chunkId(rs.getString("chunk_id"))
                .source(rs.getString("source"))
                .bodyName(rs.getString("body_name"))
                .content(rs.getString("content"))
                .similarityScore(rs.getDouble("similarity_score"))
                .build(),
            vectorLiteral,
            vectorLiteral,
            similarityThreshold,
            vectorLiteral,
            topK
        );

        log.debug("Retrieved {} chunks above similarity threshold {}", chunks.size(), similarityThreshold);
        chunks.forEach(c -> log.debug("  [{:.3f}] {} — {}", c.getSimilarityScore(), c.getBodyName(), c.getContent().substring(0, Math.min(80, c.getContent().length()))));

        return chunks;
    }

    private double[] toDoubleArray(float[] floats) {
        double[] doubles = new double[floats.length];
        for (int i = 0; i < floats.length; i++) doubles[i] = floats[i];
        return doubles;
    }
}