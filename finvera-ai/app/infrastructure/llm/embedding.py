import hashlib
import math
import os
from typing import Any, List, Optional
from app.core.settings import settings


class EmbeddingAdapter:
    """
    Embedding adapter interface and Gemini implementation (ADR-0008).
    Supports asymmetric task types: RETRIEVAL_DOCUMENT vs RETRIEVAL_QUERY.

    The deterministic pseudo-embedding is used ONLY when no real provider is configured
    (no key, a mock/fixture key, or a pytest run). When a real provider is configured, a
    provider failure raises: a hash vector served as if it were a semantic embedding makes
    retrieval silently meaningless (it did, after text-embedding-004 was shut down).
    """

    def __init__(self, api_key: Optional[str] = None, model: Optional[str] = None):
        self.api_key = api_key or settings.gemini_api_key
        self.model = model or settings.gemini_embedding_model
        self.dimension = settings.embedding_dimension
        self._client = None

        if self.api_key and self.api_key not in ("mock", "fixture"):
            # A real key that cannot build a client is a configuration fault: let it surface.
            from google import genai
            self._client = genai.Client(api_key=self.api_key)

    @property
    def is_online(self) -> bool:
        return self._client is not None and not os.environ.get("PYTEST_CURRENT_TEST")

    def _embed(self, text: str, task_type: str) -> List[float]:
        from google.genai import types

        response = self._client.models.embed_content(
            model=self.model,
            contents=text,
            config=types.EmbedContentConfig(
                task_type=task_type,
                output_dimensionality=self.dimension,
            ),
        )
        return self._values(response)

    def _values(self, response: Any) -> List[float]:
        # google-genai returns `embeddings` (a list, one per content), not `embedding`.
        embeddings = getattr(response, "embeddings", None) or []
        if not embeddings or not embeddings[0].values:
            raise RuntimeError("Embedding provider returned no vector")
        values = list(embeddings[0].values)
        if len(values) != self.dimension:
            raise RuntimeError(
                f"Embedding provider returned {len(values)} dimensions, expected {self.dimension}"
            )
        return values

    def embed_documents(self, texts: List[str]) -> List[List[float]]:
        """Embeds document chunks with RETRIEVAL_DOCUMENT task type."""
        if not texts:
            return []
        if self.is_online:
            return [self._embed(text, "RETRIEVAL_DOCUMENT") for text in texts]
        return [self._deterministic_pseudo_embedding(t) for t in texts]

    def embed_query(self, query: str) -> List[float]:
        """Embeds a search query with RETRIEVAL_QUERY task type."""
        if self.is_online:
            return self._embed(query, "RETRIEVAL_QUERY")
        return self._deterministic_pseudo_embedding(query)

    def _deterministic_pseudo_embedding(self, text: str) -> List[float]:
        """
        Produces a normalized pseudo-embedding derived deterministically from text hash and
        word content, so cosine similarity behaves predictably in tests. Never used when a
        real provider is configured outside pytest.
        """
        words = set(text.lower().split())
        vector = [0.0] * self.dimension

        # Distribute hash seeds
        h = hashlib.sha256(text.encode("utf-8")).digest()
        for i in range(self.dimension):
            byte_val = h[i % len(h)]
            vector[i] = (byte_val / 128.0) - 1.0

        # Word-based semantic signal: words map to specific dimensions
        for word in words:
            word_hash = int(hashlib.md5(word.encode("utf-8")).hexdigest(), 16)
            dim_idx = word_hash % self.dimension
            vector[dim_idx] += 2.0

        # L2 normalize
        norm = math.sqrt(sum(v * v for v in vector))
        if norm > 0:
            vector = [v / norm for v in vector]

        return vector


embedding_adapter = EmbeddingAdapter()
