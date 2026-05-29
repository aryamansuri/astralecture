-- Enable pgvector extension
CREATE EXTENSION IF NOT EXISTS vector;

-- Embeddings table
-- embedding dim = 768 (text-embedding-3-small)
CREATE TABLE IF NOT EXISTS embeddings (
    id          BIGSERIAL PRIMARY KEY,
    chunk_id    TEXT        NOT NULL UNIQUE,   -- deterministic: source + chunk_index
    source      TEXT        NOT NULL,           -- e.g. "nasa_planets", "nasa_moons"
    body_name   TEXT,                           -- e.g. "Mars", "Europa"
    content     TEXT        NOT NULL,           -- raw text of the chunk
    metadata    JSONB,                          -- arbitrary metadata (url, section, etc.)
    embedding   VECTOR(768) NOT NULL,
    created_at  TIMESTAMPTZ DEFAULT NOW()
);

-- HNSW index for fast approximate nearest-neighbour search
-- cosine distance — matches how we query (<=>)
CREATE INDEX IF NOT EXISTS embeddings_hnsw_idx
    ON embeddings
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- Response cache to avoid redundant LLM calls
CREATE TABLE IF NOT EXISTS response_cache (
    query_hash  TEXT        PRIMARY KEY,        -- SHA-256 of normalised query
    query_text  TEXT        NOT NULL,
    response    TEXT        NOT NULL,
    created_at  TIMESTAMPTZ DEFAULT NOW()
);

-- Index for cache lookup
CREATE INDEX IF NOT EXISTS response_cache_hash_idx
    ON response_cache (query_hash);