"""Configuration par variables d'environnement (fichier .env lu par Docker Compose)."""

import os
from dataclasses import dataclass, field
from pathlib import Path

BFM_HD = "rtsp://mafreebox.freebox.fr/fbxtv_pub/stream?namespace=1&service=400&flavour=hd"
DEV_PASSWORD = "nouvelan2027"


def _env(name: str, default: str = "") -> str:
    return os.environ.get(name, default).strip()


@dataclass
class Settings:
    app_env: str = field(default_factory=lambda: _env("APP_ENV", "development"))
    admin_password_hash: str = field(default_factory=lambda: _env("ADMIN_PASSWORD_HASH"))
    secret_key: str = field(default_factory=lambda: _env("SECRET_KEY"))
    session_hours: int = field(default_factory=lambda: int(_env("SESSION_HOURS", "12")))
    cookie_secure: bool = field(default_factory=lambda: _env("COOKIE_SECURE", "false").lower() == "true")
    login_max_attempts: int = field(default_factory=lambda: int(_env("LOGIN_MAX_ATTEMPTS", "5")))
    login_window_seconds: int = field(default_factory=lambda: int(_env("LOGIN_WINDOW_SECONDS", "300")))
    # Flux TV de la Freebox (RTSP, transport UDP obligatoire : la Freebox refuse le TCP).
    bfm_url: str = field(default_factory=lambda: _env("BFM_URL", BFM_HD))
    stream_enabled: bool = field(default_factory=lambda: _env("STREAM_ENABLED", "true").lower() == "true")
    # Compte à rebours de la salle de crise : vide = prochain minuit (heure de Paris), sinon date ISO.
    countdown_target: str = field(default_factory=lambda: _env("COUNTDOWN_TARGET"))
    # Les points rouges de la carte de France se multiplient pendant les N dernières minutes avant minuit.
    crisis_ramp_minutes: int = field(default_factory=lambda: int(_env("CRISIS_RAMP_MINUTES", "180")))
    intro_video: str = field(default_factory=lambda: _env("INTRO_VIDEO", "01_introduction.mp4"))
    data_dir: Path = field(default_factory=lambda: Path(_env("DATA_DIR", "./data")))
    media_dir: Path = field(default_factory=lambda: Path(_env("MEDIA_DIR", "./media")))
    hls_dir: Path = field(default_factory=lambda: Path(_env("HLS_DIR", "./hls")))
    static_dir: Path = field(default_factory=lambda: Path(_env("STATIC_DIR", str(Path(__file__).parent.parent / "static"))))

    @property
    def production(self) -> bool:
        return self.app_env == "production"
