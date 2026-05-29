package com.astralecture.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * A retrieved text chunk from pgvector, with its cosine similarity score.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RetrievedChunk {

    private String chunkId;
    private String source;
    private String bodyName;
    private String content;
    private double similarityScore;   // 1 - cosine_distance; range [0, 1]
}