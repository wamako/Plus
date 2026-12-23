FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONPATH=/app/src \
    PLUS_LYRICS_AUTH_MODE=managed \
    PLUS_LYRICS_HOST=0.0.0.0 \
    PLUS_LYRICS_PORT=8787 \
    PLUS_LYRICS_LIBRARY_DIR=/library \
    PLUS_LYRICS_DB_PATH=/data/lyrics_backend.sqlite3

WORKDIR /app
COPY pyproject.toml ./
COPY src ./src

RUN useradd --create-home --shell /bin/sh appuser \
    && mkdir -p /data /library \
    && chown -R appuser:appuser /data /app

USER appuser
EXPOSE 8787

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
  CMD ["python", "-m", "plus_lyrics.probe"]

CMD ["python", "-m", "plus_lyrics.cli", "serve"]
