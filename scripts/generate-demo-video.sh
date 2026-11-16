#!/usr/bin/env bash
# Crée une vidéo d'introduction de démonstration (20 s) si media/videos/01_introduction.mp4 n'existe pas.
# Ne remplace jamais une vraie vidéo.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=media/videos/01_introduction.mp4
[[ -e "$OUT" ]] && { echo "$OUT existe déjà, rien à faire."; exit 0; }
ffmpeg -hide_banner -loglevel error \
  -f lavfi -i "color=c=0x0b1026:s=1920x1080:r=25:d=20" \
  -f lavfi -i "sine=frequency=440:sample_rate=48000:duration=20" \
  -vf "drawtext=text='DÉMO — Introduction du Nouvel An':fontcolor=0xf2c14e:fontsize=80:x=(w-tw)/2:y=(h-th)/2-60,drawtext=text='%{eif\:20-t\:d} s':fontcolor=white:fontsize=120:x=(w-tw)/2:y=(h-th)/2+90" \
  -c:v libx264 -pix_fmt yuv420p -profile:v high -preset veryfast -crf 23 -c:a aac -b:a 128k -movflags +faststart "$OUT"
echo "Créé : $OUT"
