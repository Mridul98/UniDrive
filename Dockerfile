# UniDrive hosted server. Build: docker build -t unidrive .
FROM python:3.13-slim

COPY --from=ghcr.io/astral-sh/uv:0.9.18 /uv /usr/local/bin/uv

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    UNIDRIVE_HOME=/data \
    PORT=8080

WORKDIR /app
# Dependencies first (cached), from the lock file only.
COPY pyproject.toml uv.lock README.md ./
RUN uv sync --frozen --no-dev --no-install-project
COPY src ./src
RUN uv sync --frozen --no-dev

# Run as an unprivileged user; /data holds the catalog (mount a persistent volume there).
RUN useradd --system --uid 10001 --home /data unidrive \
    && mkdir -p /data && chown unidrive /data && chmod 700 /data
USER unidrive
VOLUME ["/data"]
EXPOSE 8080

# Secrets come from the platform, never the image: UNIDRIVE_MASTER_KEY (env) and the
# Google client file mounted at UNIDRIVE_GOOGLE_CLIENT_FILE.
CMD ["/app/.venv/bin/unidrive", "serve", "--hosted"]
