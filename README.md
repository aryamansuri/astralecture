# Astralecture — Astronomy RAG Chat

A **Retrieval-Augmented Generation (RAG)** system built from scratch that answers astronomy questions grounded in real NASA planetary data. No LangChain. No magic abstractions. Every layer is explicit.

```
NASA APIs → Python chunker/embedder → pgvector (PostgreSQL)
                                           ↓
                          User query → Spring Boot retrieval API
                                           ↓
                          Context injection → LLM API → WebSocket stream → UI
```

## Architecture

```
astralecture/
├── backend/          # Spring Boot — query embedding, vector retrieval, LLM orchestration
├── frontend/         # Vite + vanilla JS — chat UI with streaming WebSocket support
├── scripts/          # Python — NASA data ingestion, chunking, embedding, pgvector upsert
├── docs/             # Architecture diagram, sequence diagram
└── docker-compose.yml
```

## Why This Is Interesting

Most RAG demos use LangChain end-to-end. This one owns the retrieval layer:

- **Chunking strategy** lives in Python (`scripts/ingest.py`) — configurable overlap, size, metadata tagging
- **Embedding** calls the embeddings API directly, no wrapper — works with OpenAI or Ollama
- **Vector storage** uses pgvector's `<=>` cosine distance operator in raw SQL
- **Retrieval** happens inside a Spring Boot service — query is embedded on the fly, top-K chunks are fetched ranked by cosine similarity, injected as context
- **LLM call** is made from Java with the assembled prompt, response is streamed back to the client via WebSocket

## Stack

| Layer | Tech | Why |
|-------|------|-----|
| Vector DB | PostgreSQL + pgvector | Production-grade, not a toy DB |
| Backend | Spring Boot 3 (Java 21) | Same pattern as prod ML serving infra |
| Embeddings | OpenAI `text-embedding-3-small` or Ollama `nomic-embed-text` | Configurable |
| LLM | OpenAI `gpt-4o-mini` or Ollama `llama3.2` | Configurable |
| Frontend | Vite + vanilla JS | No framework overhead |
| Infra | Docker Compose | One command to run everything |

## Quickstart

### Prerequisites
- Docker + Docker Compose
- OpenAI API key **or** Ollama (free, runs locally)

### Option A — Run free with Ollama (no API key needed)

1. Install Ollama from https://ollama.com, then pull the models:

```bash
ollama pull nomic-embed-text
ollama pull llama3.2
ollama serve
```

2. Create a `.env` file in the project root:

```
OPENAI_API_KEY=ollama
EMBEDDING_MODEL=nomic-embed-text
CHAT_MODEL=llama3.2
OPENAI_BASE_URL=http://host.docker.internal:11434/v1
```

3. Boot everything:

```bash
docker compose up --build
```

### Option B — Run with OpenAI

1. Create a `.env` file in the project root:

```
OPENAI_API_KEY=sk-your-key-here
```

2. Boot everything:

```bash
docker compose up --build
```

---

The ingest script runs automatically on first boot, pulls NASA data, embeds it, and loads vectors into pgvector. Takes ~2 minutes.

Then open **http://localhost:5173** and ask something like:
- *"How does Jupiter's magnetic field compare to Earth's?"*
- *"What's the surface pressure on Venus?"*
- *"Explain how planetary rings form"*

### Manual Ingest (optional)

```bash
cd scripts
pip install -r requirements.txt
python ingest.py --chunk-size 512 --overlap 64
```

## RAG Pipeline Detail

### 1. Ingestion (`scripts/ingest.py`)

```
NASA Solar System API
        ↓
 fetch_planet_data()     — pulls body facts, composition, atmosphere data
        ↓
 chunk_text()            — splits on sentence boundaries, respects token limits
        ↓
 embed_chunks()          — batched calls to embeddings API (OpenAI or Ollama)
        ↓
 upsert_vectors()        — INSERT INTO embeddings ... ON CONFLICT DO UPDATE
```

### 2. Retrieval (`backend/.../EmbeddingService.java`)

```java
// 1. Embed the incoming query
float[] queryVector = openAiClient.embed(query);

// 2. Cosine similarity search in pgvector
// SELECT content, metadata, 1 - (embedding <=> ?) AS score
// FROM embeddings ORDER BY embedding <=> ? LIMIT 5

List<Chunk> topK = vectorStore.similaritySearch(queryVector, 5);
```

### 3. Inference (`backend/.../ChatService.java`)

```java
String context = topK.stream()
    .map(Chunk::content)
    .collect(Collectors.joining("\n\n---\n\n"));

String prompt = PromptTemplate.build(context, userQuery);

// Stream response chunks back via WebSocket
openAiClient.streamCompletion(prompt, session::sendText);
```

## Sequence Diagram

```
Client          WebSocket       ChatService     EmbeddingService    pgvector        OpenAI
  |                |                |                  |               |               |
  |-- connect ---->|                |                  |               |               |
  |-- query ------>|                |                  |               |               |
  |                |--- onMessage ->|                  |               |               |
  |                |                |--- embed(query)->|               |               |
  |                |                |<-- vector -------|               |               |
  |                |                |--- SELECT ... <=> ? ------------>|               |
  |                |                |<-- top-K chunks -----------------|               |
  |                |                |--- buildPrompt()                 |               |
  |                |                |--- streamCompletion(prompt) -------------------->|
  |                |                |<-- token, token, token ... ----------------------|
  |<-- stream -----|<-- sendText ---|                  |               |               |
```

## Caching

Responses are cached by query hash (SHA-256) in a `ConcurrentHashMap`. Repeated identical queries skip the LLM call entirely. In production this would be Redis.

## Environment Variables

| Variable | OpenAI | Ollama (free) |
|----------|--------|---------------|
| `OPENAI_API_KEY` | `sk-...` your key | `ollama` |
| `OPENAI_BASE_URL` | *(omit)* | `http://host.docker.internal:11434/v1` |
| `EMBEDDING_MODEL` | `text-embedding-3-small` | `nomic-embed-text` |
| `CHAT_MODEL` | `gpt-4o-mini` | `llama3.2` |
| `POSTGRES_USER` | `astralecture` (default) | `astralecture` (default) |
| `POSTGRES_PASSWORD` | `astralecture` (default) | `astralecture` (default) |
| `TOP_K_CHUNKS` | `5` (default) | `5` (default) |
| `CHUNK_SIZE` | `512` (default) | `512` (default) |

## Resume Context

This project demonstrates:
- **RAG pipeline ownership** — chunking, embedding, and retrieval written from scratch without LangChain
- **pgvector** — vector similarity search using PostgreSQL's `<=>` cosine distance operator
- **Spring Boot as an inference API** — query embedding, retrieval, context injection, and streamed response in Java
- **WebSocket streaming** — token-by-token response delivery matching production LLM serving patterns
- **Docker Compose** — full local stack with health checks and service dependencies