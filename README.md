# 🥂 Escape du Nouvel An 2027

Pilotage de la TV de l'escape game du Nouvel An. Tourne sur le même Raspberry Pi que l'escape de Noël
(`~/noel2026`, port 80), **sans le modifier** : application séparée dans `~/nouvelan`, port **8082**.

| Interface | URL | Pour qui |
|---|---|---|
| Télévision | `http://192.168.1.5:8082/tv-nouvelan` | box Google TV (appli « TV Nouvel An ») |
| Maître du jeu | `http://192.168.1.5:8082/admin-nouvelan` | téléphone du MJ (même mot de passe que Noël) |
| Santé | `http://192.168.1.5:8082/api/nouvelan/health` | supervision |

## Déroulé

1. Au démarrage, la TV affiche **le direct BFM TV**, relayé depuis la Freebox, et le garde indéfiniment.
2. Dans l'admin, **▶ Start introduction** : la TV coupe BFM et lance `media/videos/01_introduction.mp4`.
3. À la fin de la vidéo : **salle de crise** animée, affichée indéfiniment (bouton « 🚨 Afficher la salle de crise » pour y aller
   directement). **↺ Revenir au direct BFM** pour recommencer.

## Salle de crise (`static/crise/`)

L'image `salle-de-crise.jpg` sert de fond ; chaque écran de l'image est recouvert par un contenu animé :

| Écran | Contenu |
|---|---|
| TV1 à TV4 | caméras de surveillance (Tour Eiffel, Arc de Triomphe, Notre-Dame, Louvre), images générées avec gpt-image, horodatage en direct |
| TV5 | « PROTOCOLE RÉVOLUTION DU NOUVEL AN » + compte à rebours rouge jusqu'à minuit (heure de Paris) |
| TV6 | statut des 4 clés USB, à cocher dans l'admin (« Missions ») |
| TV7 | carte du monde, points rouges en mouvement vers la France |
| TV8 | carte de France : de 2 à 32 villes en alerte pendant les `CRISIS_RAMP_MINUTES` dernières minutes (Paris en dernier) |
| TV9 à TV11 | heure de New York, Londres et Pékin |
| Bas de l'écran | bandeau « FLASH INFO » défilant, messages « SOURCE + texte » éditables dans l'admin (section « Bandeau défilant ») |

Les cartes sont des tracés réels (Natural Earth via world-atlas), précalculés dans `static/crise/geo.js` par
`scripts/build-geo.mjs` (à lancer dans un dossier avec `npm i d3-geo@3.1.1 topojson-client@3.1.0 world-atlas@2.0.2`).
La position des écrans est mesurée sur l'image (tableau `SCREENS` de `crise.js`) : à refaire si l'image de fond change.
Répétition à une autre heure : `COUNTDOWN_TARGET` dans `~/nouvelan/.env`, puis `docker compose up -d` sur le Pi.

L'état est conservé dans `data/state.json` : si la TV recharge la page pendant l'introduction, la vidéo reprend au bon endroit.

## Clés USB des missions

Chaque clé (FAT32) porte à sa racine un fichier `nouvelan-mission.txt` contenant son numéro (`1` à `4`).
Branchée sur le Pi, elle est lue par `scripts/usb-watcher.py` (service systemd `nouvelan-usb`, hors Docker,
installé par `deploy-pi.sh`) qui coche la mission : TV6 et l'admin se mettent à jour, la montre s'arrête pour la
mission 1. Débrancher la clé ne décoche rien ; la case de l'admin reste utilisable à la main.
Logs : `journalctl -u nouvelan-usb -f`.

## Montre « sous canapé » (`watch-wearos/`)

Galaxy Watch SM-R800 flashée sous Wear OS : elle sonne à l'affichage de la salle de crise, vibre « SOUS CANAPE »
en morse une fois au poignet et s'arrête quand la clé de la mission 1 est branchée. Appli en kiosque ; l'admin
peut forcer la sonnerie ou l'arrêter. Installation et sortie du kiosque : `watch-wearos/README.md`.

## Direct BFM (Freebox)

ffmpeg (dans le conteneur) lit le flux RTSP de la Freebox
(`rtsp://mafreebox.freebox.fr/fbxtv_pub/stream?namespace=1&service=400&flavour=hd`, BFM TV HD, canal 13)
et le convertit en HLS (segments de 2 s en RAM). La vidéo H.264 est recopiée telle quelle et seul le son est
réencodé en AAC : environ 35 à 50 % d'un cœur du Pi 3 (sur 4), Noël n'est pas gêné. Le flux n'est relayé que pendant la phase BFM.

- La Freebox **refuse le RTSP en TCP** (erreur 461) : transport UDP, d'où `network_mode: host` dans `compose.yml`.
- Autres chaînes : `curl http://mafreebox.freebox.fr/freeboxtv/playlist.m3u`, puis changer `BFM_URL` dans `~/nouvelan/.env`.
- Si le Wi-Fi est juste, utiliser `flavour=sd` (720×576).
- Si le flux se fige, ffmpeg est relancé automatiquement.
- **BFM est entrelacé (1080i)**, et chaque box ne sait le lire que d'une façon :
  - Mi Box (Android 9) : WebView incapable de le décoder → **lecteur natif d'Android** (`tv-kiosk/.../NativeLive.java`,
    piloté par la page via l'objet JS `NouvelAnTv`) ;
  - Google TV Streamer (Android 14) : son lecteur natif HLS n'a pas de décodeur vidéo (son sans image) → **hls.js** dans la
    WebView (Chrome 157), qui le décode très bien. Le choix se fait dans `tv.js` selon la version d'Android.
- ffmpeg tourne en permanence (même pendant l'intro et la salle de crise) : le retour au direct est immédiat.
- Salle de crise et petites box : n'animer que `transform`/`opacity` d'éléments HTML ; pas de filtre SVG, de SMIL,
  de `mix-blend-mode` ni de surcouche animée (mesuré : 7 images/s sur la Mi Box sinon).
- Sur la Mi Box, `screencap` ne capture pas la couche vidéo native : un écran noir en capture ne veut pas dire « pas d'image »
  (vérifier avec `adb shell dumpsys media.player`, ligne `numFramesTotal`).

## Déploiement (depuis le PC, WSL)

```bash
./scripts/deploy-pi.sh             # build arm64 (buildx) + envoi de l'image + compose up
./scripts/deploy-pi.sh --no-image  # code Python, pages, vidéos, compose.yml (rapide)
```

La vraie vidéo d'introduction : la déposer dans `media/videos/01_introduction.mp4` (MP4 H.264 + AAC), puis
`./scripts/deploy-pi.sh --no-image`. La vidéo actuelle est une **démo** générée par `scripts/generate-demo-video.sh`.

## Appli TV (`tv-kiosk/`)

Copie de l'appli « TV Noël », paquet `fr.nouvelan2027.tvkiosk` : les deux applis cohabitent sur la box.
WebView plein écran, son sans clic, écran toujours allumé ; Accueil la ferme (pas de mode kiosque).

```bash
cd tv-kiosk
./build.sh
TV=13878580370047 ./setup-tv.sh          # Mi Box 3 en USB (ou TV=IP:PORT en adb Wi-Fi)
```

## Développement

```bash
uv venv .venv && uv pip install -p .venv -r requirements-dev.txt
.venv/bin/python -m pytest -q
STREAM_ENABLED=false .venv/bin/uvicorn app.main:create_app --factory --port 8082   # mot de passe : nouvelan2027
```
