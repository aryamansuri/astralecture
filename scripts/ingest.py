#!/usr/bin/env python3
"""
Astralecture — NASA data ingestion pipeline.

Flow:
  1. Fetch planetary / body data from NASA's open APIs (no auth required)
  2. Chunk text with configurable size + overlap (sentence-aware)
  3. Batch-embed chunks via OpenAI text-embedding-3-small
  4. Upsert vectors into pgvector (idempotent — safe to re-run)
"""

import os
import re
import json
import hashlib
import logging
import argparse
import time
from dataclasses import dataclass, asdict
from typing import Generator

import requests
import psycopg2
from psycopg2.extras import execute_values
from openai import OpenAI

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s  %(levelname)-8s  %(message)s",
    datefmt="%H:%M:%S",
)
log = logging.getLogger(__name__)

# ── Configuration ─────────────────────────────────────────────────────────────

OPENAI_API_KEY   = os.environ["OPENAI_API_KEY"]
EMBEDDING_MODEL  = os.environ.get("EMBEDDING_MODEL", "text-embedding-3-small")
EMBEDDING_DIM    = 1536

PG_HOST     = os.environ.get("POSTGRES_HOST", "localhost")
PG_DB       = os.environ.get("POSTGRES_DB", "astralecture")
PG_USER     = os.environ.get("POSTGRES_USER", "astralecture")
PG_PASSWORD = os.environ.get("POSTGRES_PASSWORD", "astralecture")

# NASA Solar System OpenData API — no API key required
NASA_BODIES_URL = "https://api.le-systeme-solaire.net/rest/bodies"

# Additional text from NASA planetary fact sheets (public domain)
# We embed these as supplemental context
NASA_SUPPLEMENTAL: list[dict] = [
    {
        "body": "Mercury",
        "source": "nasa_fact_sheet",
        "text": (
            "Mercury is the smallest planet in our solar system and the closest to the Sun. "
            "Its surface is heavily cratered and similar in appearance to Earth's Moon. "
            "Mercury has a very thin exosphere — no meaningful atmosphere — so it cannot "
            "trap heat. Temperatures swing from -180°C at night to 430°C during the day. "
            "The planet has a large iron core that makes up about 85% of its radius, "
            "generating a weak but detectable magnetic field. A Mercurian year (one orbit "
            "around the Sun) takes just 88 Earth days, but a solar day on Mercury lasts "
            "176 Earth days because of its slow rotation and orbital resonance. NASA's "
            "MESSENGER spacecraft orbited Mercury from 2011 to 2015, mapping the entire "
            "surface and revealing vast volcanic plains and ancient impact basins."
        ),
    },
    {
        "body": "Venus",
        "source": "nasa_fact_sheet",
        "text": (
            "Venus is often called Earth's twin because of its similar size and mass, but "
            "its surface is a hellscape: average surface temperature of 465°C, atmospheric "
            "pressure 92 times that of Earth, and clouds of sulfuric acid. The atmosphere "
            "is 96.5% carbon dioxide, creating a runaway greenhouse effect. Venus rotates "
            "very slowly and in the opposite direction to most planets — a Venusian day is "
            "longer than its year. The surface, revealed by radar mapping from the Magellan "
            "spacecraft, shows vast volcanic plains, highland regions (tessera), and "
            "thousands of volcanoes. Recent research suggests some volcanoes may still be "
            "active. Venus has no moons and no magnetic field."
        ),
    },
    {
        "body": "Mars",
        "source": "nasa_fact_sheet",
        "text": (
            "Mars is a cold desert world with a thin carbon dioxide atmosphere about 1% as "
            "dense as Earth's. Its surface hosts the solar system's largest volcano "
            "(Olympus Mons, 22 km tall) and longest canyon system (Valles Marineris, "
            "4000 km long). Mars has two small moons, Phobos and Deimos, likely captured "
            "asteroids. Evidence for ancient river channels, lake beds, and hydrated "
            "minerals strongly suggests liquid water existed billions of years ago. The "
            "polar ice caps contain both water ice and frozen CO2. NASA's Perseverance "
            "rover is currently collecting rock samples for eventual return to Earth. "
            "Mars has a 24h37min day and seasons like Earth due to a similar axial tilt."
        ),
    },
    {
        "body": "Jupiter",
        "source": "nasa_fact_sheet",
        "text": (
            "Jupiter is the largest planet in the solar system — 1300 Earths would fit "
            "inside it. It is a gas giant with no solid surface; its visible 'surface' is "
            "the tops of ammonia ice clouds. The Great Red Spot is a storm wider than "
            "Earth that has persisted for at least 350 years. Jupiter's magnetic field is "
            "14 times stronger than Earth's, creating intense radiation belts. It has 95 "
            "known moons; the four Galilean moons (Io, Europa, Ganymede, Callisto) were "
            "discovered by Galileo in 1610. Europa is a prime candidate for extraterrestrial "
            "life, hiding a liquid ocean under its icy crust. Jupiter rotates in just under "
            "10 hours — the fastest of any planet — causing its equatorial bulge."
        ),
    },
    {
        "body": "Saturn",
        "source": "nasa_fact_sheet",
        "text": (
            "Saturn is famous for its spectacular ring system, made of ice and rock ranging "
            "from microscopic dust to chunks as large as houses. The rings span 282,000 km "
            "but are only about 10–100 metres thick. Saturn is the least dense planet in "
            "the solar system — it would float on water. It has 146 known moons; Titan, "
            "the largest, is the only moon with a thick atmosphere and has lakes of liquid "
            "methane. The Cassini spacecraft orbited Saturn from 2004 to 2017, revealing "
            "its complex ring structure, hexagonal polar storm, and geysers of water ice "
            "erupting from the moon Enceladus. Saturn completes one orbit of the Sun in "
            "29.5 Earth years."
        ),
    },
    {
        "body": "Uranus",
        "source": "nasa_fact_sheet",
        "text": (
            "Uranus is an ice giant with a unique feature: it rotates on its side, with an "
            "axial tilt of 98 degrees, likely caused by a massive ancient collision. This "
            "means its poles experience 42-year periods of continuous sunlight or darkness. "
            "Uranus has a faint ring system and 28 known moons, all named after Shakespeare "
            "and Alexander Pope characters. Its blue-green color comes from methane gas "
            "absorbing red light. Uranus has the coldest atmosphere of any planet at -224°C, "
            "despite being closer to the Sun than Neptune. Only Voyager 2 has visited "
            "Uranus, during a brief flyby in 1986. Scientists are lobbying for a dedicated "
            "Uranus orbiter as the next flagship planetary mission."
        ),
    },
    {
        "body": "Neptune",
        "source": "nasa_fact_sheet",
        "text": (
            "Neptune is the outermost planet and the windiest in the solar system, with "
            "supersonic winds reaching 2100 km/h. Like Uranus, it is an ice giant, but it "
            "radiates significantly more heat than it receives from the Sun, suggesting an "
            "internal heat source. Neptune has 16 known moons; Triton orbits in the opposite "
            "direction to Neptune's rotation and is slowly spiraling inward — in about "
            "3.6 billion years it will be torn apart into a ring. Neptune's Great Dark Spot, "
            "observed by Voyager 2 in 1989, was a storm system that had disappeared by the "
            "time Hubble observed Neptune in 1994. Neptune takes 165 Earth years to orbit "
            "the Sun once."
        ),
    },
    {
        "body": "Moon",
        "source": "nasa_fact_sheet",
        "text": (
            "Earth's Moon is the fifth largest moon in the solar system and the only "
            "extraterrestrial body humans have visited. It formed about 4.5 billion years "
            "ago, likely from debris ejected when a Mars-sized body collided with early "
            "Earth. The Moon is tidally locked to Earth — we always see the same face. "
            "Its surface is covered in regolith (fine dust) created by billions of years "
            "of meteorite impacts. The Apollo missions (1969–1972) returned 382 kg of "
            "lunar samples. NASA's Artemis program aims to return humans to the Moon, "
            "including the first woman and person of color. The lunar poles host water "
            "ice in permanently shadowed craters, a resource for future lunar outposts."
        ),
    },
    {
        "body": "Pluto",
        "source": "nasa_fact_sheet",
        "text": (
            "Pluto is a dwarf planet in the Kuiper Belt, reclassified from planet status "
            "in 2006 by the International Astronomical Union. NASA's New Horizons spacecraft "
            "performed a flyby in July 2015, revealing a surprisingly complex world with "
            "a heart-shaped nitrogen ice plain (Tombaugh Regio), mountain ranges of water "
            "ice, and a thin haze atmosphere. Pluto has five moons; Charon is so large "
            "relative to Pluto that they orbit a common center of mass between them — a "
            "binary dwarf planet system. Pluto's day is 6.4 Earth days and its year is "
            "248 Earth years."
        ),
    },
    {
        "body": "General",
        "source": "nasa_solar_system_overview",
        "text": (
            "The solar system formed about 4.6 billion years ago from a collapsing cloud "
            "of gas and dust. The Sun contains 99.8% of the solar system's total mass. "
            "The inner solar system contains four rocky terrestrial planets: Mercury, "
            "Venus, Earth, and Mars. The asteroid belt between Mars and Jupiter contains "
            "millions of rocky bodies, the largest being the dwarf planet Ceres. The outer "
            "solar system has four gas and ice giants: Jupiter, Saturn, Uranus, Neptune. "
            "Beyond Neptune lies the Kuiper Belt, home to Pluto and thousands of icy bodies. "
            "The Oort Cloud, a theoretical shell of icy bodies, extends to the edge of the "
            "Sun's gravitational influence. Cosmic rays, solar wind, and the heliosphere "
            "define the boundary between our solar system and interstellar space."
        ),
    },
]


# ── Data structures ───────────────────────────────────────────────────────────

@dataclass
class Chunk:
    chunk_id: str      # deterministic hash
    source: str
    body_name: str
    content: str
    metadata: dict


# ── Step 1: Fetch NASA data ───────────────────────────────────────────────────

def fetch_nasa_bodies() -> list[dict]:
    """Fetch planetary body data from the Solar System OpenData API."""
    log.info("Fetching planetary body data from NASA Solar System API…")
    try:
        resp = requests.get(NASA_BODIES_URL, timeout=30)
        resp.raise_for_status()
        bodies = resp.json().get("bodies", [])
        # Filter to main solar system bodies to keep scope manageable
        interesting_types = {"planet", "dwarf planet", "moon", "star"}
        filtered = [
            b for b in bodies
            if b.get("bodyType", "").lower() in interesting_types
        ]
        log.info("Fetched %d bodies (%d total)", len(filtered), len(bodies))
        return filtered
    except Exception as exc:
        log.warning("NASA API unavailable (%s) — using supplemental data only", exc)
        return []


def body_to_text(body: dict) -> str:
    """Convert a NASA body dict to a descriptive text paragraph."""
    name      = body.get("englishName", "Unknown")
    btype     = body.get("bodyType", "unknown")
    mass_val  = body.get("mass", {})
    mass      = f"{mass_val.get('massValue', '?')} × 10^{mass_val.get('massExponent', '?')} kg" if mass_val else "unknown"
    gravity   = body.get("gravity", "unknown")
    avg_temp  = body.get("avgTemp", "unknown")
    moons     = body.get("moons") or []
    moon_count = len(moons)
    density   = body.get("density", "unknown")
    escape_v  = body.get("escape", "unknown")

    parts = [
        f"{name} is a {btype} in our solar system.",
        f"Mass: {mass}." if mass_val else "",
        f"Surface gravity: {gravity} m/s²." if gravity != "unknown" else "",
        f"Average temperature: {avg_temp} K." if avg_temp != "unknown" else "",
        f"Density: {density} g/cm³." if density != "unknown" else "",
        f"Escape velocity: {escape_v} m/s." if escape_v != "unknown" else "",
        f"{name} has {moon_count} known moon(s)." if moon_count > 0 else "",
    ]
    return " ".join(p for p in parts if p)


# ── Step 2: Chunk text ────────────────────────────────────────────────────────

def split_into_sentences(text: str) -> list[str]:
    """Naive sentence splitter that handles abbreviations reasonably well."""
    # Split on sentence-ending punctuation followed by whitespace + capital
    sentences = re.split(r'(?<=[.!?])\s+(?=[A-Z])', text.strip())
    return [s.strip() for s in sentences if s.strip()]


def chunk_text(
    text: str,
    chunk_size: int = 512,
    overlap: int = 64,
) -> list[str]:
    """
    Split text into overlapping chunks bounded by approximate token count.
    Uses sentence boundaries to avoid mid-sentence cuts.
    1 token ≈ 4 characters (conservative estimate).
    """
    chars_per_chunk  = chunk_size  * 4
    chars_per_overlap = overlap   * 4

    sentences = split_into_sentences(text)
    chunks: list[str] = []
    current = ""

    for sentence in sentences:
        if len(current) + len(sentence) <= chars_per_chunk:
            current += (" " if current else "") + sentence
        else:
            if current:
                chunks.append(current.strip())
            # Start new chunk, optionally with overlap from the end of the previous
            overlap_text = current[-chars_per_overlap:] if chars_per_overlap else ""
            current = overlap_text + (" " if overlap_text else "") + sentence

    if current:
        chunks.append(current.strip())

    return chunks


def build_chunks(bodies: list[dict], chunk_size: int, overlap: int) -> list[Chunk]:
    """Combine NASA API bodies + supplemental data → Chunk list."""
    chunks: list[Chunk] = []

    # From API
    for body in bodies:
        name = body.get("englishName", "Unknown")
        text = body_to_text(body)
        if not text.strip():
            continue
        for idx, chunk_text_piece in enumerate(chunk_text(text, chunk_size, overlap)):
            chunk_id = hashlib.sha256(f"nasa_api:{name}:{idx}:{chunk_text_piece[:64]}".encode()).hexdigest()[:32]
            chunks.append(Chunk(
                chunk_id=chunk_id,
                source="nasa_solar_system_api",
                body_name=name,
                content=chunk_text_piece,
                metadata={
                    "body_type": body.get("bodyType"),
                    "chunk_index": idx,
                    "api_id": body.get("id"),
                },
            ))

    # From supplemental
    for entry in NASA_SUPPLEMENTAL:
        body_name = entry["body"]
        source    = entry["source"]
        for idx, chunk_text_piece in enumerate(chunk_text(entry["text"], chunk_size, overlap)):
            chunk_id = hashlib.sha256(f"{source}:{body_name}:{idx}:{chunk_text_piece[:64]}".encode()).hexdigest()[:32]
            chunks.append(Chunk(
                chunk_id=chunk_id,
                source=source,
                body_name=body_name,
                content=chunk_text_piece,
                metadata={"chunk_index": idx},
            ))

    log.info("Built %d chunks total", len(chunks))
    return chunks


# ── Step 3: Embed ─────────────────────────────────────────────────────────────

def embed_chunks(chunks: list[Chunk], client: OpenAI, batch_size: int = 100) -> list[list[float]]:
    """Batch-embed chunks using OpenAI's embedding API."""
    embeddings: list[list[float]] = []
    texts = [c.content for c in chunks]

    log.info("Embedding %d chunks (batch_size=%d)…", len(texts), batch_size)
    for i in range(0, len(texts), batch_size):
        batch = texts[i : i + batch_size]
        log.info("  Embedding batch %d–%d…", i, i + len(batch))
        response = client.embeddings.create(
            model=EMBEDDING_MODEL,
            input=batch,
        )
        for item in response.data:
            embeddings.append(item.embedding)
        # Be polite to the API
        time.sleep(0.1)

    log.info("Embedding complete — %d vectors", len(embeddings))
    return embeddings


# ── Step 4: Upsert into pgvector ──────────────────────────────────────────────

def get_db_connection():
    return psycopg2.connect(
        host=PG_HOST,
        dbname=PG_DB,
        user=PG_USER,
        password=PG_PASSWORD,
    )


def upsert_vectors(chunks: list[Chunk], embeddings: list[list[float]]) -> None:
    """Upsert chunk embeddings into pgvector. Idempotent via ON CONFLICT."""
    log.info("Upserting %d vectors into pgvector…", len(chunks))
    conn = get_db_connection()
    try:
        with conn.cursor() as cur:
            rows = [
                (
                    chunk.chunk_id,
                    chunk.source,
                    chunk.body_name,
                    chunk.content,
                    json.dumps(chunk.metadata),
                    embedding,
                )
                for chunk, embedding in zip(chunks, embeddings)
            ]
            execute_values(
                cur,
                """
                INSERT INTO embeddings (chunk_id, source, body_name, content, metadata, embedding)
                VALUES %s
                ON CONFLICT (chunk_id) DO UPDATE SET
                    content   = EXCLUDED.content,
                    metadata  = EXCLUDED.metadata,
                    embedding = EXCLUDED.embedding
                """,
                rows,
                template="(%s, %s, %s, %s, %s::jsonb, %s::vector)",
            )
        conn.commit()
        log.info("Upsert complete.")
    finally:
        conn.close()


def check_already_ingested() -> bool:
    """Skip ingestion if data already exists (idempotent re-runs)."""
    try:
        conn = get_db_connection()
        with conn.cursor() as cur:
            cur.execute("SELECT COUNT(*) FROM embeddings")
            count = cur.fetchone()[0]
        conn.close()
        if count > 0:
            log.info("Found %d existing embeddings — skipping ingest.", count)
            return True
    except Exception:
        pass
    return False


# ── Main ──────────────────────────────────────────────────────────────────────

def main():
    parser = argparse.ArgumentParser(description="Astralecture ingest pipeline")
    parser.add_argument("--chunk-size",  type=int, default=int(os.environ.get("CHUNK_SIZE", 512)))
    parser.add_argument("--overlap",     type=int, default=int(os.environ.get("CHUNK_OVERLAP", 64)))
    parser.add_argument("--force",       action="store_true", help="Re-ingest even if data exists")
    args = parser.parse_args()

    if not args.force and check_already_ingested():
        return

    client = OpenAI(
        api_key="ollama",
        base_url=os.environ.get("OPENAI_BASE_URL", "http://host.docker.internal:11434/v1")
    )

    # 1. Fetch
    bodies = fetch_nasa_bodies()

    # 2. Chunk
    chunks = build_chunks(bodies, args.chunk_size, args.overlap)

    # 3. Embed
    embeddings = embed_chunks(chunks, client)

    # 4. Store
    upsert_vectors(chunks, embeddings)

    log.info("Pipeline complete. %d chunks stored in pgvector.", len(chunks))


if __name__ == "__main__":
    main()