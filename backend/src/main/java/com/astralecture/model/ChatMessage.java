package com.astralecture.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * WebSocket message envelope.
 *
 * Inbound  (client → server): type = "query",  content = user's question
 * Outbound (server → client): type = "token"   — streaming LLM token
 *                             type = "done"    — stream complete
 *                             type = "error"   — something went wrong
 *                             type = "sources" — JSON list of source chunks used
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatMessage {

    private String type;
    private String content;
}