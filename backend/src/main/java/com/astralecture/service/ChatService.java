package com.astralecture.service;

import com.astralecture.config.OpenAiProperties;
import com.astralecture.model.RetrievedChunk;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

    private final EmbeddingService embeddingService;
    private final PromptTemplate promptTemplate;
    private final ResponseCacheService cacheService;
    private final WebClient openAiWebClient;
    private final OpenAiProperties openAiProperties;
    private final ObjectMapper objectMapper;

    /**
     * Full RAG pipeline:
     * 1. Cache lookup
     * 2. Retrieval
     * 3. Prompt assembly
     * 4. Stream LLM response
     * 5. Cache result
     * 6. Notify completion
     */
    public List<RetrievedChunk> handleQuery(
        String query,
        Consumer<String> tokenHandler,
        Runnable doneHandler
    ) {
        log.info("Handling query: '{}'", query);

        // ─────────────────────────────────────────────────────────────
        // 1. Cache lookup
        // ─────────────────────────────────────────────────────────────
        var cachedResponse = cacheService.get(query);

        if (cachedResponse.isPresent()) {
            log.info("Cache hit — returning cached response");

            tokenHandler.accept(cachedResponse.get());
            doneHandler.run();

            return List.of();
        }

        // ─────────────────────────────────────────────────────────────
        // 2. Retrieval
        // ─────────────────────────────────────────────────────────────
        List<RetrievedChunk> chunks =
            embeddingService.retrieveRelevantChunks(query);

        log.info(
            "Retrieved {} relevant chunks for query",
            chunks.size()
        );

        if (chunks.isEmpty()) {
            log.warn(
                "No relevant chunks found — answering from model knowledge only"
            );
        }

        // ─────────────────────────────────────────────────────────────
        // 3. Prompt assembly
        // ─────────────────────────────────────────────────────────────
        String userMessage =
            promptTemplate.buildUserMessage(chunks, query);

        log.debug(
            "Built prompt ({} chars)",
            userMessage.length()
        );

        // ─────────────────────────────────────────────────────────────
        // 4. Stream completion
        // ─────────────────────────────────────────────────────────────
        StringBuilder fullResponse = new StringBuilder();

        streamCompletion(userMessage, token -> {
            fullResponse.append(token);
            tokenHandler.accept(token);
        });

        // ─────────────────────────────────────────────────────────────
        // 5. Cache result
        // ─────────────────────────────────────────────────────────────
        cacheService.put(query, fullResponse.toString());

        log.info(
            "Cached response ({} chars)",
            fullResponse.length()
        );

        // ─────────────────────────────────────────────────────────────
        // 6. Notify completion
        // ─────────────────────────────────────────────────────────────
        doneHandler.run();

        return chunks;
    }

    /**
     * Streams completion chunks from OpenAI-compatible API.
     *
     * Ollama returns raw JSON chunks:
     *
     * {
     *   "choices":[
     *     {
     *       "delta":{
     *         "content":"Mars"
     *       }
     *     }
     *   ]
     * }
     */
    private void streamCompletion(
        String userMessage,
        Consumer<String> tokenHandler
    ) {
        ObjectNode requestBody =
            buildChatRequest(userMessage, true);

        try {
            openAiWebClient.post()
                .uri("/chat/completions")
                .bodyValue(requestBody)
                .retrieve()
                .bodyToFlux(String.class)
                .doOnNext(line -> {

                    log.info(
                        "RAW LLM RESPONSE: {}",
                        line
                    );

                    if (line == null
                        || line.isBlank()
                        || line.contains("[DONE]")) {
                        return;
                    }

                    try {

                        JsonNode node =
                            objectMapper.readTree(line);

                        JsonNode content = node
                            .path("choices")
                            .path(0)
                            .path("delta")
                            .path("content");

                        if (!content.isMissingNode()
                            && !content.isNull()) {

                            String token =
                                content.asText();

                            log.info(
                                "PARSED TOKEN = [{}]",
                                token
                            );

                            tokenHandler.accept(token);
                        }

                    } catch (Exception e) {

                        log.error(
                            "Failed to parse chunk: {}",
                            line,
                            e
                        );
                    }
                })
                .blockLast();

        } catch (Exception e) {

            log.error(
                "Streaming completion failed",
                e
            );

            throw new RuntimeException(
                "LLM streaming failed: " + e.getMessage(),
                e
            );
        }
    }

    private ObjectNode buildChatRequest(
        String userMessage,
        boolean stream
    ) {
        ObjectNode body =
            objectMapper.createObjectNode();

        body.put(
            "model",
            openAiProperties.getChatModel()
        );

        body.put(
            "max_tokens",
            openAiProperties.getMaxTokens()
        );

        body.put(
            "temperature",
            openAiProperties.getTemperature()
        );

        body.put(
            "stream",
            stream
        );

        ArrayNode messages =
            body.putArray("messages");

        ObjectNode systemMsg =
            messages.addObject();

        systemMsg.put("role", "system");
        systemMsg.put(
            "content",
            promptTemplate.getSystemPrompt()
        );

        ObjectNode userMsg =
            messages.addObject();

        userMsg.put("role", "user");
        userMsg.put("content", userMessage);

        return body;
    }
}