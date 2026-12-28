from pathlib import Path
from typing import Optional
from dotenv import dotenv_values
from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    # Service info
    app_name: str = "finvera-ai"
    environment: str = "development"

    # Security (X-Internal-Api-Key). No default: a missing shared secret fails
    # startup (Constitution "Configuration"); the former dev placeholder is refused.
    internal_api_key: str

    # Gemini LLM & Embedding (ADR-0002, ADR-0008, research R-005)
    gemini_api_key: Optional[str] = None
    gemini_generation_model: str = "gemini-helium"
    # text-embedding-004 was shut down 2026-01-14; gemini-embedding-2 truncated to 768 keeps the
    # Qdrant collection shape. The version bump excludes every vector written before the fix.
    gemini_embedding_model: str = "gemini-embedding-2"
    embedding_dimension: int = 768
    embedding_version: str = "gemini-embedding-2-d768"

    # Qdrant Vector DB (research R-006)
    qdrant_url: Optional[str] = None
    qdrant_host: str = "localhost"
    qdrant_port: int = 6333
    qdrant_collection_name: str = "research_chunks_v1"

    # Ingestion Callback (finvera-be URL)
    backend_internal_api_url: str = "http://127.0.0.1:8080/internal/v1"

    # Feature 007 - AI Analyst (research R-005, R-010)
    analyst_max_tool_calls: int = 10
    # Feature 015 / Q-55: sector-basis valuations on the owner's machine measured 8-18 s before the
    # bulk-peer fix and ~1-2 s after; 40 s keeps headroom for full-market universe scans (SCREENING, STRATEGY_SCAN).
    analyst_tool_call_timeout_seconds: float = 120.0
    # Whole /analyst/ask budget. Must stay below Spring's ask-timeout (600 s) and SSE/read timeouts (660 s),
    # or a still-running answer is marked STALE_PROCESSING and its result discarded.
    analyst_ask_timeout_seconds: float = 540.0
    # One Gemini request (tool proposal, screener conversion, or one synthesis stream).
    llm_call_timeout_seconds: float = 120.0

    @field_validator("internal_api_key")
    @classmethod
    def _reject_missing_or_placeholder_key(cls, value: str) -> str:
        if not value or not value.strip() or value == "dev-internal-key-change-in-prod":
            raise ValueError(
                "INTERNAL_API_KEY must be set to a real shared secret; blank and the dev placeholder are refused"
            )
        return value

    @field_validator("gemini_api_key", mode="before")
    @classmethod
    def resolve_gemini_api_key(cls, v: Optional[str]) -> Optional[str]:
        # If environment has a placeholder or empty, look into .env directly
        if not v or "PASTE_" in v or "YOUR_GEMINI_API_KEY" in v or v in ("mock", "fixture", "changeme"):
            env_path = Path(__file__).resolve().parent.parent.parent / ".env"
            if env_path.exists():
                file_vals = dotenv_values(env_path)
                file_key = file_vals.get("GEMINI_API_KEY")
                if file_key and "PASTE_" not in file_key and "YOUR_GEMINI_API_KEY" not in file_key:
                    return file_key.strip()
            return None
        return v.strip()


settings = Settings()

