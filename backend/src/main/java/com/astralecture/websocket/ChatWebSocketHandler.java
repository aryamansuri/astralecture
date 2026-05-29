package com.astralecture.websocket;

import com.astralecture.model.ChatMessage;
import com.astralecture.model.RetrievedChunk;
import com.astralecture.service.ChatService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Handles WebSocket connections on /ws/chat.
 *
 * Protocol:
 *   Client sends:  {"type": "query", "content": "How big is Jupiter?"}
 *   Server sends:  {"type": "token",   "content": "Jupiter"}    ← streaming
 *                  {"type": "token",   "content": " is..."}     ← streaming
 *                  {"type": "sources", "content": "[{...}]"}    ← JSON source list
 *                  {"type": "done",    "content": ""}           ← stream complete
 *                  {"type": "error",   "content": "message"}    ← on failure
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatWebSocketHandler extends TextWebSocketHandler {

    private final ChatService chatService;
    private final ObjectMapper objectMapper;

    // Use a virtual thread executor (Java 21) — one thread per WebSocket query
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("WebSocket connection established: {}", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String payload = message.getPayload();
        log.debug("Received WebSocket message: {}", payload);

        executor.submit(() -> processQuery(session, payload));
    }

    private void processQuery(WebSocketSession session, String payload) {
        try {
            ChatMessage inbound = objectMapper.readValue(payload, ChatMessage.class);

            if (!"query".equals(inbound.getType())) {
                log.warn("Unknown message type: {}", inbound.getType());
                return;
            }

            String query = inbound.getContent();
            if (query == null || query.isBlank()) {
                sendMessage(session, "error", "Query cannot be empty");
                return;
            }

            log.info("Processing query from session {}: '{}'", session.getId(), query);

            // Run RAG pipeline; stream tokens back via WebSocket
            List<RetrievedChunk> sources = chatService.handleQuery(
                query,
                token -> sendMessage(session, "token", token),
                () -> {
                    // no-op here; we send sources before done below
                }
            );

            // Send source attribution
            if (!sources.isEmpty()) {
                String sourcesJson = objectMapper.writeValueAsString(
                    sources.stream().map(c -> new SourceDto(
                        c.getBodyName(),
                        c.getSource(),
                        Math.round(c.getSimilarityScore() * 100.0) / 100.0
                    )).toList()
                );
                sendMessage(session, "sources", sourcesJson);
            }

            // Signal stream complete
            sendMessage(session, "done", "");

        } catch (Exception e) {
            log.error("Error processing WebSocket query", e);
            try {
                sendMessage(session, "error", "An error occurred: " + e.getMessage());
            } catch (Exception ignored) {}
        }
    }

    private synchronized void sendMessage(WebSocketSession session, String type, String content) {

        log.info("SENDING WS [{}] = {}", type, content);

        if (!session.isOpen()) {
            log.warn("Tried to send to closed session {}", session.getId());
            return;
        }
        try {
            ChatMessage msg = new ChatMessage(type, content);
            session.sendMessage(new TextMessage(objectMapper.writeValueAsString(msg)));
        } catch (IOException e) {
            log.error("Failed to send WebSocket message", e);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("WebSocket connection closed: {} ({})", session.getId(), status);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.error("WebSocket transport error for session {}", session.getId(), exception);
    }

    /** Lightweight DTO for source attribution sent to the client. */
    record SourceDto(String bodyName, String source, double score) {}
}