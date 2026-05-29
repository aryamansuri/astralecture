package com.astralecture.service;

import com.astralecture.model.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Assembles the final prompt sent to the LLM from retrieved context + user query.
 *
 * Design choices:
 *  - System prompt instructs the model to stay grounded in provided context
 *  - Context chunks are separated by --- delimiters with source attribution
 *  - Model is told to admit uncertainty rather than hallucinate
 */
@Component
public class PromptTemplate {

    private static final String SYSTEM_PROMPT = """
        You are Astralecture, an astronomy assistant with deep knowledge of our solar system.
        
        You answer questions based ONLY on the context passages provided below. Each passage comes
        from NASA planetary data. If the context doesn't contain enough information to answer
        confidently, say so clearly — do not invent facts.
        
        Be concise but informative. Use scientific terminology accurately. When citing specific
        numbers (temperatures, distances, masses), only state them if they appear in the context.
        """;

    /**
     * Build the user message by injecting retrieved context before the query.
     */
    public String buildUserMessage(List<RetrievedChunk> contextChunks, String userQuery) {
        String context = contextChunks.stream()
            .map(chunk -> String.format(
                "[Source: %s | Body: %s | Relevance: %.2f]\n%s",
                chunk.getSource(),
                chunk.getBodyName() != null ? chunk.getBodyName() : "General",
                chunk.getSimilarityScore(),
                chunk.getContent()
            ))
            .collect(Collectors.joining("\n\n---\n\n"));

        return String.format("""
            CONTEXT FROM NASA PLANETARY DATA:
            
            %s
            
            ---
            
            QUESTION: %s
            """, context, userQuery);
    }

    public String getSystemPrompt() {
        return SYSTEM_PROMPT;
    }
}