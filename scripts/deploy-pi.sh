#!/usr/bin/env bash
# Déploiement sur le Raspberry Pi (lancé depuis le PC, WSL).
#
#   ./scripts/deploy-pi.sh            construit l'image arm64, l'envoie, synchronise et (re)démarre
#   ./scripts/deploy-pi.sh --no-image synchronise seulement les fichiers (code, pages, vidéos, compose) et redémarre
#
# Le Pi 3 (1 Go) ne peut pas compiler : l'image est construite ici avec buildx puis chargée par docker load.
# Le .env est créé sur le Pi au premier passage, avec le même mot de passe admin que l'escape de Noël.
set -euo pipefail
cd "$(dirname "$0")/.."
PI="${PI:-alex@192.168.1.5}"
DIR="${PI_DIR:-nouvelan}"
IMAGE=nouvelan2027:latest
SEND_IMAGE=1
for arg in "$@"; do
  case "$arg" in
    --no-image) SEND_IMAGE=0 ;;
    -h|--help) sed -n '2,9p' "$0"; exit 0 ;;
    *) echo "option inconnue : $arg" >&2; exit 2 ;;
  esac
done
say() { printf '\n\033[1;33m▶ %s\033[0m\n' "$*"; }

ssh "$PI" "mkdir -p ~/$DIR/{data,media/videos,scripts}"

if (( SEND_IMAGE )); then
  say "Construction de l'image arm64"
  docker buildx build --platform linux/arm64 -t "$IMAGE" --load .
  say "Envoi de l'image au Pi"
  TMP="$(mktemp --suffix=.tar.gz)"; trap 'rm -f "$TMP"' EXIT
  docker save "$IMAGE" | gzip -1 > "$TMP"
  scp -q "$TMP" "$PI:$DIR/nouvelan-image.tar.gz"
  # Pas dans /tmp : sur le Pi, c'est de la RAM (tmpfs).
  ssh "$PI" "gunzip -c ~/$DIR/nouvelan-image.tar.gz | docker load && rm -f ~/$DIR/nouvelan-image.tar.gz"
fi

say "Synchronisation des fichiers"
rsync -a compose.yml .env.example "$PI:$DIR/"
rsync -a --info=progress2 media/ "$PI:$DIR/media/"
rsync -a --delete static/ "$PI:$DIR/static/"
rsync -a --delete --exclude __pycache__ app/ "$PI:$DIR/app/"
rsync -a scripts/usb-watcher.py scripts/nouvelan-usb.service "$PI:$DIR/scripts/"

say "Configuration et démarrage"
ssh "$PI" DIR="$DIR" bash -s <<'REMOTE'
set -euo pipefail
cd ~/"$DIR"
if [[ ! -f .env ]]; then
  cp .env.example .env
  HASH="$(grep -E '^ADMIN_PASSWORD_HASH=scrypt:' ~/noel2026/.env | cut -d= -f2- || true)"
  [[ -n "$HASH" ]] || { echo "Hash introuvable dans ~/noel2026/.env : renseignez ADMIN_PASSWORD_HASH dans ~/$DIR/.env" >&2; exit 1; }
  sed -i "s|^ADMIN_PASSWORD_HASH=.*|ADMIN_PASSWORD_HASH=$HASH|" .env
  chmod 600 .env
  echo ".env créé (mot de passe admin = celui de Noël)"
fi
# Surveillant des clés USB (hors Docker, en root) : copié dans /opt pour ne pas exécuter en root un fichier modifiable par alex
sudo install -D -m 755 -o root -g root scripts/usb-watcher.py /opt/nouvelan/usb-watcher.py
sudo install -m 644 scripts/nouvelan-usb.service /etc/systemd/system/nouvelan-usb.service
sudo systemctl daemon-reload
sudo systemctl enable nouvelan-usb >/dev/null 2>&1
sudo systemctl restart nouvelan-usb
docker compose up -d --remove-orphans
# Code et pages sont montés en volume : sans redémarrage, uvicorn garderait l'ancien code.
docker compose restart app
docker image prune -f >/dev/null 2>&1 || true
PORT="$(grep -E '^HTTP_PORT=' .env | cut -d= -f2)"; PORT="${PORT:-8082}"
for _ in $(seq 1 30); do
  curl -fsS "http://localhost:$PORT/api/nouvelan/health" && { echo; break; }
  sleep 2
done
IP="$(hostname -I | awk '{print $1}')"
echo "TV    : http://$IP:$PORT/tv-nouvelan"
echo "Admin : http://$IP:$PORT/admin-nouvelan"
REMOTE
