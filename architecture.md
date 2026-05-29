# Astralecture System Architecture

## Overview

Astralecture is a Retrieval-Augmented Generation (RAG) application that answers astronomy questions using real NASA planetary data.

Instead of relying solely on an LLM's pretrained knowledge, the system retrieves semantically relevant NASA content from a vector database and injects that context into the prompt before generating a response.

The application consists of:

- Vite frontend
- Spring Boot backend
- PostgreSQL + pgvector vector database
- Ollama-hosted LLM
- NASA planetary datasets

---

# Architecture

```text
┌─────────────────────────────────────────────────────────────────┐
│                        Docker Compose                          │
│                                                                 │
│  ┌──────────────┐    ┌──────────────┐    ┌──────────────────┐  │
│  │   Frontend   │    │   Backend    │    │   PostgreSQL     │  │
│  │  Vite / JS   │◄──►│ Spring Boot  │◄──►│  + pgvector      │  │
│  │  Port 5173   │    │  Port 8080   │    │  Port 5432       │  │
│  └──────────────┘    └──────┬───────┘    └──────────────────┘  │
│                             │                                   │
│                             ▼                                   │
│                    ┌────────────────┐                          │
│                    │     Ollama     │                          │
│                    │    llama3.2    │                          │
│                    │ OpenAI API     │                          │
│                    │ Compatible     │                          │
│                    └────────────────┘                          │
│                                                                 │
│                    ┌────────────────┐                          │
│                    │ Embedding API  │                          │
│                    └────────────────┘                          │
│                                                                 │
│                    ┌────────────────┐                          │
│                    │ Ingest Script  │                          │
│                    │    Python      │                          │
│                    └────────────────┘                          │
│                             │                                   │
│                     NASA Fact Sheets                            │
└─────────────────────────────────────────────────────────────────┘
```

---

## Request Flow

When a user submits a question, the system follows the pipeline below:

```text
1. User enters a question
        │
        ▼

2. Frontend sends WebSocket message

{
  "type": "query",
  "content": "What is Mars?"
}

        │
        ▼

3. ChatWebSocketHandler receives request
        │
        ▼

4. ChatService checks response cache

        ┌─────────────┐
        │ Cache Hit   │
        └──────┬──────┘
               │
               ▼
      Stream cached response
               │
               ▼
              Done

        ┌─────────────┐
        │ Cache Miss  │
        └──────┬──────┘
               │
               ▼

5. Generate embedding for query
        │
        ▼

6. Retrieve top matching chunks using pgvector
        │
        ▼

7. Build prompt using:
   • Retrieved context
   • Source metadata
   • User question
        │
        ▼

8. Call Ollama Chat Completion API
        │
        ▼

9. Stream tokens back over WebSocket
        │
        ▼

10. Send retrieved sources
        │
        ▼

11. Cache response
```

---

## Retrieval Pipeline

The retrieval layer grounds responses in NASA data before the LLM generates an answer.

```text
User Question
      │
      ▼
Generate Embedding
      │
      ▼
pgvector Similarity Search
      │
      ▼
Top Matching Chunks
      │
      ▼
Prompt Construction
      │
      ▼
LLM Generation
      │
      ▼
Streaming Response
```

---

## Ingestion Pipeline

Before the application can answer questions, NASA content must be processed and stored.

```text
NASA Fact Sheets
        │
        ▼
Load Raw Content
        │
        ▼
Chunk Documents
        │
        ▼
Generate Embeddings
        │
        ▼
Store Vectors
        │
        ▼
Ready For Retrieval
```

Each chunk includes metadata such as:

- Planet name
- Source document
- Chunk index
- Additional descriptive information

The ingestion pipeline is idempotent and can be safely re-run without creating duplicate records.

---

## Database Schema

### Embeddings Table

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE embeddings (
    id          BIGSERIAL PRIMARY KEY,
    chunk_id    TEXT UNIQUE,
    source      TEXT,
    body_name   TEXT,
    content     TEXT,
    metadata    JSONB,
    embedding   VECTOR(768),
    created_at  TIMESTAMPTZ
);
```

### Vector Index

```sql
CREATE INDEX embeddings_hnsw_idx
ON embeddings
USING hnsw (embedding vector_cosine_ops)
WITH (
    m = 16,
    ef_construction = 64
);
```

---

## Response Cache

To reduce latency and avoid unnecessary LLM calls, responses are cached using a normalized query hash.

```text
Query
  │
  ▼
SHA-256 Hash
  │
  ▼
Cache Lookup
```

If a cached response exists, the system immediately streams the stored answer without performing retrieval or inference.

---

## Key Design Decisions

### Why pgvector Instead of Pinecone?

Most production systems already use PostgreSQL.

Using pgvector demonstrates how vector search can be integrated into existing infrastructure without introducing a separate vector database.

### Why Spring Boot?

Spring Boot remains one of the most widely used enterprise backend frameworks.

Building a RAG system in Java demonstrates familiarity with production backend architecture beyond the typical Python ecosystem.

### Why Not LangChain?

The retrieval pipeline is implemented manually:

- Embedding generation
- Vector retrieval
- Prompt construction
- Response streaming
- Caching

Implementing these components directly demonstrates understanding of how RAG systems work internally rather than relying on framework abstractions.

### Why WebSockets?

LLM responses can take several seconds to generate.

Streaming tokens over WebSockets provides immediate feedback and creates a significantly better user experience than waiting for an entire response to complete.

---

## Current Limitations

- Retrieval currently relies entirely on semantic similarity.
- Queries for a specific planet can occasionally retrieve chunks about other planets.
- No reranking layer is currently implemented.
- Citations are displayed separately from generated text.
- The knowledge base is limited to NASA planetary fact sheets.

---

## Technologies Used

### Backend

- Java 21
- Spring Boot
- Spring WebSocket
- Spring WebFlux

### Database

- PostgreSQL
- pgvector

### AI

- Ollama
- Llama 3.2
- Embedding model

### Frontend

- Vite
- JavaScript
- WebSocket API

### Infrastructure

- Docker
- Docker Compose

---

## Future Improvements

- Metadata-aware retrieval
- Hybrid keyword + vector search
- Reranking retrieved chunks
- Conversation memory
- Citation-aware generation
- Additional NASA datasets
- Retrieval evaluation metrics
- Monitoring and observability dashboards

---

## Summary

Astralecture demonstrates a complete end-to-end RAG architecture using Spring Boot, pgvector, WebSockets, and LLM inference.

The system retrieves relevant NASA content, injects it into prompts, streams generated responses to users, and caches results for improved performance.

The project showcases practical skills in backend engineering, vector search, LLM integration, real-time communication, and production-oriented system design.