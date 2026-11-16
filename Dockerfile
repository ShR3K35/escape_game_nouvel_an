# syntax=docker/dockerfile:1.7
# Escape du Nouvel An : FastAPI + pages statiques + ffmpeg (relais du direct BFM de la Freebox).
# Image construite sur le PC pour le Pi 3 (arm64) : voir scripts/build-push-pi.sh
FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1 PIP_DISABLE_PIP_VERSION_CHECK=1 \
    TZ=Europe/Paris APP_ENV=production DATA_DIR=/data MEDIA_DIR=/media HLS_DIR=/hls STATIC_DIR=/app/static
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg tzdata \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY requirements.txt ./
RUN pip install -r requirements.txt
COPY app ./app
COPY static ./static
RUN useradd --uid 1000 --user-group --no-create-home nouvelan && mkdir -p /data /media/videos /hls \
    && chown -R 1000:1000 /data /hls
USER 1000:1000
ENV HTTP_PORT=8082
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
  CMD ["python", "-c", "import os,urllib.request,sys; sys.exit(0 if urllib.request.urlopen(f'http://127.0.0.1:{os.environ[\"HTTP_PORT\"]}/api/nouvelan/health', timeout=4).status == 200 else 1)"]
CMD ["sh", "-c", "exec uvicorn app.main:create_app --factory --host 0.0.0.0 --port ${HTTP_PORT} --no-access-log --ws-ping-interval 20"]
