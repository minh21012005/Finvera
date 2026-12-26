FROM python:3.13-slim

WORKDIR /app

# Install uv for fast dependency resolution
COPY --from=ghcr.io/astral-sh/uv:latest /uv /uvx /bin/

# Cài đúng phiên bản đã khoá trong uv.lock (giống môi trường đã test), không resolve lại
COPY pyproject.toml uv.lock ./
RUN uv sync --frozen --no-install-project --no-cache
ENV PATH="/app/.venv/bin:$PATH"

# Copy application source code
COPY app/ ./app/

EXPOSE 8000

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
