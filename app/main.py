"""Escape game du Nouvel An : TV + admin.

Phases de la TV :
  bfm    direct BFM TV (Freebox) en boucle, jusqu'à l'appui sur « Démarrer l'introduction »
  intro  vidéo d'introduction locale (media/videos/01_introduction.mp4)
  ended  l'introduction est finie : salle de crise animée (static/crise/), affichée indéfiniment

Routes (préfixées pour cohabiter un jour avec l'escape de Noël derrière un même proxy) :
  /tv-nouvelan, /admin-nouvelan, /api/nouvelan/*, /nouvelan-hls/*, /nouvelan-media/*, /nouvelan-static/*
"""

import asyncio
import json
import logging
import os
import time
from contextlib import asynccontextmanager
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
from pathlib import Path

from fastapi import Depends, FastAPI, HTTPException, Request, Response, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel

from .config import DEV_PASSWORD, Settings
from .security import LoginRateLimiter, SessionSigner, hash_password, load_or_create_secret, verify_password
from .stream import BfmRelay

logging.basicConfig(level=os.environ.get("LOG_LEVEL", "INFO"), format="%(asctime)s %(levelname)s %(name)s %(message)s")
log = logging.getLogger("nouvelan")

COOKIE = "nouvelan_session"
PHASES = ("bfm", "intro", "ended")
MISSIONS = 4
TICKER_MAX = 30
TICKER_MAX_LEN = 300
# Bandeau défilant de la salle de crise : « SOURCE  message » (deux espaces après la source).
DEFAULT_TICKER = [
    "AFP  Coupures de courant inexpliquées dans plusieurs arrondissements de Paris à quelques heures du réveillon",
    "LE PARISIEN  Une clé USB contenant des codes classés secret-défense aurait disparu cette nuit",
    "REUTERS  Les services de renseignement européens redoutent une cyberattaque d'ampleur inédite à minuit",
    "FRANCE INFO  Le PC Jupiter est activé : les autorités appellent la population au calme",
    "LE MONDE  Le mystérieux « Protocole Révolution » évoqué par plusieurs sources sécuritaires",
]
PARIS = ZoneInfo("Europe/Paris")
WATCH_STATES = ("idle", "ringing", "morse", "silent", "done")
# Seul le surveillant USB, qui tourne sur le Pi lui-même (réseau « host »), peut signaler une clé branchée.
LOCAL_HOSTS = {"127.0.0.1", "::1"}


def normalize_ticker(message: str) -> str:
    """Espaces superflus retirés, en gardant les deux espaces qui séparent la source du texte."""
    message = message.strip()
    if "  " not in message:
        return " ".join(message.split())
    source, text = message.split("  ", 1)
    return f"{' '.join(source.split())}  {' '.join(text.split())}"


def countdown_target(now: float, override: str = "") -> float:
    """Minuit (heure de Paris) visé par le compte à rebours de la salle de crise.

    Jusqu'à 6 h du matin, on garde le minuit qui vient de passer : le compte à rebours reste à 00:00:00
    au lieu de repartir pour 24 h juste après le passage à la nouvelle année."""
    if override:
        dt = datetime.fromisoformat(override)
        return (dt if dt.tzinfo else dt.replace(tzinfo=PARIS)).timestamp()
    local = datetime.fromtimestamp(now, PARIS)
    midnight = local.replace(hour=0, minute=0, second=0, microsecond=0)
    if local.hour >= 6:
        midnight = (midnight + timedelta(days=1)).replace(tzinfo=PARIS)
    return midnight.timestamp()


class NoCacheStatic(StaticFiles):
    """Segments HLS : jamais de cache (la playlist change toutes les 2 s)."""

    cache_control = "no-store"

    async def get_response(self, path, scope):
        resp = await super().get_response(path, scope)
        resp.headers["Cache-Control"] = self.cache_control
        return resp


class RevalidatedStatic(NoCacheStatic):
    """Pages, scripts, images : revalidés à chaque chargement (sinon la WebView garde l'ancienne version)."""

    cache_control = "no-cache"


def static_version(static_dir: Path) -> str:
    """Date de la dernière modification des fichiers statiques : change à chaque déploiement d'une retouche."""
    return str(max((f.stat().st_mtime_ns for f in static_dir.rglob("*") if f.is_file()), default=0))


class LoginBody(BaseModel):
    password: str


class MissionBody(BaseModel):
    done: bool


class TickerBody(BaseModel):
    messages: list[str]


class Game:
    """État persistant (data/state.json) : survit à un redémarrage du Pi."""

    def __init__(self, data_dir: Path):
        self.path = data_dir / "state.json"
        self.phase = "bfm"
        self.intro_started_at: float | None = None
        self.missions = [False] * MISSIONS
        self.ticker = list(DEFAULT_TICKER)
        try:
            raw = json.loads(self.path.read_text())
            if raw.get("phase") in PHASES:
                self.phase = raw["phase"]
                self.intro_started_at = raw.get("intro_started_at")
            saved = raw.get("missions") or []
            self.missions = [bool(saved[i]) if i < len(saved) else False for i in range(MISSIONS)]
            if isinstance(raw.get("ticker"), list):
                self.ticker = [str(m) for m in raw["ticker"]]
        except (FileNotFoundError, ValueError):
            pass

    def save(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps({"phase": self.phase, "intro_started_at": self.intro_started_at,
                                   "missions": self.missions, "ticker": self.ticker}))
        tmp.replace(self.path)


def create_app(settings: Settings | None = None) -> FastAPI:
    s = settings or Settings()
    password_hash = s.admin_password_hash
    if not password_hash:
        if s.production:
            raise RuntimeError("ADMIN_PASSWORD_HASH obligatoire en production")
        password_hash = hash_password(DEV_PASSWORD)
        log.warning("mot de passe admin de développement : %s", DEV_PASSWORD)
    signer = SessionSigner(load_or_create_secret(s.secret_key, s.data_dir), password_hash, s.session_hours * 3600)
    limiter = LoginRateLimiter(s.login_max_attempts, s.login_window_seconds)
    game = Game(s.data_dir)
    sockets: dict[WebSocket, str] = {}
    watch = {"state": None, "on_wrist": False, "battery": None, "seen_at": None}
    # Forçage depuis l'admin : None (jeu normal), "ring" (sonne comme au début du jeu) ou "stop" (muette).
    # Levé au prochain changement de phase.
    watch_override: dict[str, str | None] = {"value": None}

    def intro_available() -> bool:
        return (s.media_dir / "videos" / s.intro_video).is_file()

    version = static_version(s.static_dir)

    def snapshot() -> dict:
        return {
            "type": "state",
            "version": version,
            "phase": game.phase,
            "intro_started_at": game.intro_started_at,
            "server_time": time.time(),
            "intro_url": f"/nouvelan-media/videos/{s.intro_video}",
            "intro_available": intro_available(),
            "bfm_ready": relay.ready,
            "bfm_error": relay.last_error,
            "tv_count": sum(1 for r in sockets.values() if r == "tv"),
            "watch": {**watch, "connected": any(r == "watch" for r in sockets.values()),
                      "override": watch_override["value"]},
            "missions": game.missions,
            "ticker": game.ticker,
            "countdown_target": countdown_target(time.time(), s.countdown_target),
            "crisis_ramp_minutes": s.crisis_ramp_minutes,
        }

    async def broadcast() -> None:
        msg = snapshot()
        for ws in list(sockets):
            try:
                await ws.send_json(msg)
            except Exception:  # noqa: BLE001 - client parti
                sockets.pop(ws, None)

    relay = BfmRelay(s.bfm_url, s.hls_dir, broadcast)

    async def apply_phase(phase: str) -> None:
        game.phase = phase
        watch_override["value"] = None
        game.intro_started_at = time.time() if phase == "intro" else (game.intro_started_at if phase == "ended" else None)
        game.save()
        # Le relais BFM tourne en permanence : le retour au direct est ainsi immédiat
        # (sinon ~8 s de connexion à la Freebox + démarrage du lecteur, écran noir pendant ce temps).
        log.info("phase -> %s", phase)
        await broadcast()

    @asynccontextmanager
    async def lifespan(_app: FastAPI):
        s.hls_dir.mkdir(parents=True, exist_ok=True)
        if s.stream_enabled:
            relay.start()
        yield
        await relay.shutdown()

    app = FastAPI(title="Nouvel An", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    def require_admin(request: Request) -> None:
        if not signer.verify(request.cookies.get(COOKIE)):
            raise HTTPException(401, "Connexion requise")

    # ------------------------------------------------------------------ pages
    @app.get("/", include_in_schema=False)
    def home():
        return RedirectResponse("/admin-nouvelan")

    @app.get("/tv-nouvelan", include_in_schema=False)
    def tv_page():
        return FileResponse(s.static_dir / "tv.html", headers={"Cache-Control": "no-cache"})

    @app.get("/admin-nouvelan", include_in_schema=False)
    def admin_page():
        return FileResponse(s.static_dir / "admin.html", headers={"Cache-Control": "no-cache"})

    # -------------------------------------------------------------------- API
    @app.get("/api/nouvelan/health")
    def health():
        return {"status": "ok", "phase": game.phase, "bfm_ready": relay.ready}

    @app.get("/api/nouvelan/state")
    def state():
        return snapshot()

    @app.post("/api/nouvelan/auth/login")
    def login(body: LoginBody, request: Request, response: Response):
        key = request.client.host if request.client else "?"
        wait = limiter.retry_after(key)
        if wait:
            raise HTTPException(429, f"Trop d'essais, réessayez dans {wait} s")
        if not verify_password(body.password, password_hash):
            limiter.failure(key)
            raise HTTPException(401, "Mot de passe incorrect")
        limiter.success(key)
        response.set_cookie(COOKIE, signer.issue(), max_age=signer.max_age, httponly=True,
                            samesite="lax", secure=s.cookie_secure, path="/")
        return {"ok": True}

    @app.post("/api/nouvelan/auth/logout")
    def logout(response: Response):
        response.delete_cookie(COOKIE, path="/")
        return {"ok": True}

    @app.get("/api/nouvelan/auth/me")
    def me(request: Request):
        return {"authenticated": signer.verify(request.cookies.get(COOKIE))}

    @app.post("/api/nouvelan/intro/start", dependencies=[Depends(require_admin)])
    async def intro_start():
        await apply_phase("intro")
        return snapshot()

    @app.post("/api/nouvelan/bfm", dependencies=[Depends(require_admin)])
    async def back_to_bfm():
        await apply_phase("bfm")
        return snapshot()

    async def mark_mission(number: int, done: bool, source: str) -> dict:
        if not 1 <= number <= MISSIONS:
            raise HTTPException(404, "Mission inconnue")
        game.missions[number - 1] = done
        if number == 1 and done:
            watch_override["value"] = None  # la clé de la montre récupérée : fin de tout forçage
        game.save()
        log.info("mission %d -> %s (%s)", number, "récupérée" if done else "en attente", source)
        await broadcast()
        return snapshot()

    @app.post("/api/nouvelan/missions/{number}", dependencies=[Depends(require_admin)])
    async def set_mission(number: int, body: MissionBody):
        return await mark_mission(number, body.done, "admin")

    @app.post("/api/nouvelan/watch/{command}", dependencies=[Depends(require_admin)])
    async def force_watch(command: str):
        if command not in ("ring", "stop", "auto"):
            raise HTTPException(404, "Commande inconnue")
        watch_override["value"] = None if command == "auto" else command
        log.info("montre forcée : %s", command)
        await broadcast()
        return snapshot()

    @app.post("/api/nouvelan/usb/{number}")
    async def usb_plugged(number: int, request: Request):
        """Appelé par scripts/usb-watcher.py quand une clé portant nouvelan-mission.txt est branchée sur le Pi."""
        if (request.client.host if request.client else "") not in LOCAL_HOSTS:
            raise HTTPException(403, "Réservé au Raspberry Pi")
        return await mark_mission(number, True, "clé USB")

    @app.put("/api/nouvelan/ticker", dependencies=[Depends(require_admin)])
    async def set_ticker(body: TickerBody):
        messages = [m for m in (normalize_ticker(m) for m in body.messages) if m]
        if len(messages) > TICKER_MAX:
            raise HTTPException(422, f"{TICKER_MAX} messages au maximum")
        if any(len(m) > TICKER_MAX_LEN for m in messages):
            raise HTTPException(422, f"{TICKER_MAX_LEN} caractères au maximum par message")
        game.ticker = messages
        game.save()
        log.info("bandeau : %d messages", len(messages))
        await broadcast()
        return snapshot()

    @app.post("/api/nouvelan/crise", dependencies=[Depends(require_admin)])
    async def show_crisis():
        # Affiche directement la salle de crise (sans passer par l'introduction).
        await apply_phase("ended")
        return snapshot()

    @app.post("/api/nouvelan/tv/intro-ended")
    async def intro_ended():
        # Envoyé par la TV à la fin de la vidéo (sans authentification : la TV n'a pas de session).
        if game.phase == "intro":
            await apply_phase("ended")
        return {"ok": True}

    async def watch_status(text: str) -> None:
        try:
            msg = json.loads(text)
        except ValueError:
            return
        if msg.get("type") != "watch" or msg.get("state") not in WATCH_STATES:
            return
        battery = msg.get("battery")
        new = {"state": msg["state"], "on_wrist": bool(msg.get("on_wrist")),
               "battery": int(battery) if isinstance(battery, (int, float)) else None}
        changed = any(watch[k] != v for k, v in new.items())
        if changed and watch["state"] != new["state"]:
            log.info("montre : %s%s", new["state"], " (au poignet)" if new["on_wrist"] else "")
        watch.update(new, seen_at=time.time())
        if changed:
            await broadcast()

    @app.websocket("/api/nouvelan/ws")
    async def ws(websocket: WebSocket):
        await websocket.accept()
        role = websocket.query_params.get("role")
        sockets[websocket] = role if role in ("tv", "watch") else "other"
        await broadcast()
        try:
            while True:
                text = await websocket.receive_text()  # pings du client, ou statut de la montre
                if sockets[websocket] == "watch" and text.startswith("{"):
                    await watch_status(text)
        except WebSocketDisconnect:
            pass
        finally:
            sockets.pop(websocket, None)
            await broadcast()

    # ---------------------------------------------------------------- fichiers
    s.hls_dir.mkdir(parents=True, exist_ok=True)
    (s.media_dir / "videos").mkdir(parents=True, exist_ok=True)
    app.mount("/nouvelan-hls", NoCacheStatic(directory=s.hls_dir), name="hls")
    app.mount("/nouvelan-media", StaticFiles(directory=s.media_dir), name="media")
    app.mount("/nouvelan-static", RevalidatedStatic(directory=s.static_dir), name="static")
    return app
