from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from app.config import DEV_PASSWORD, Settings
from app.main import create_app


@pytest.fixture
def client(tmp_path: Path):
    (tmp_path / "media" / "videos").mkdir(parents=True)
    (tmp_path / "media" / "videos" / "01_introduction.mp4").write_bytes(b"x")
    s = Settings(app_env="development", data_dir=tmp_path / "data", media_dir=tmp_path / "media",
                 hls_dir=tmp_path / "hls", stream_enabled=False)
    with TestClient(create_app(s)) as c:
        yield c


def login(c):
    assert c.post("/api/nouvelan/auth/login", json={"password": DEV_PASSWORD}).status_code == 200


def test_pages(client):
    assert "TV Nouvel An" in client.get("/tv-nouvelan").text
    assert "Admin Nouvel An" in client.get("/admin-nouvelan").text
    assert client.get("/nouvelan-static/vendor/hls.min.js").status_code == 200


def test_start_requires_admin(client):
    assert client.post("/api/nouvelan/intro/start").status_code == 401
    assert client.post("/api/nouvelan/auth/login", json={"password": "faux"}).status_code == 401


def test_intro_flow_and_tv_push(client):
    login(client)
    with client.websocket_connect("/api/nouvelan/ws?role=tv") as ws:
        first = ws.receive_json()
        assert first["phase"] == "bfm" and first["tv_count"] == 1 and first["intro_available"]
        assert client.post("/api/nouvelan/intro/start").json()["phase"] == "intro"
        assert ws.receive_json()["phase"] == "intro"
        client.post("/api/nouvelan/tv/intro-ended")
        assert ws.receive_json()["phase"] == "ended"
        assert client.post("/api/nouvelan/bfm").json()["phase"] == "bfm"


def test_state_persists(tmp_path):
    s = Settings(app_env="development", data_dir=tmp_path / "d", media_dir=tmp_path / "m",
                 hls_dir=tmp_path / "h", stream_enabled=False)
    with TestClient(create_app(s)) as c:
        login(c)
        c.post("/api/nouvelan/intro/start")
    with TestClient(create_app(s)) as c:
        assert c.get("/api/nouvelan/state").json()["phase"] == "intro"


def test_missions_and_crisis(client):
    login(client)
    assert client.get("/api/nouvelan/state").json()["missions"] == [False] * 4
    assert client.post("/api/nouvelan/missions/2", json={"done": True}).json()["missions"] == [False, True, False, False]
    assert client.post("/api/nouvelan/missions/5", json={"done": True}).status_code == 404
    assert client.post("/api/nouvelan/crise").json()["phase"] == "ended"


def test_countdown_target():
    from datetime import datetime

    from app.main import PARIS, countdown_target

    ts = lambda *a: datetime(*a, tzinfo=PARIS).timestamp()  # noqa: E731
    assert countdown_target(ts(2026, 12, 31, 22, 0)) == ts(2027, 1, 1, 0, 0)
    assert countdown_target(ts(2027, 1, 1, 0, 30)) == ts(2027, 1, 1, 0, 0)  # reste à 00:00:00 après minuit
    assert countdown_target(ts(2026, 11, 15, 15, 0), "2026-12-31T23:59:00") == ts(2026, 12, 31, 23, 59)


def test_ticker(client):
    assert len(client.get("/api/nouvelan/state").json()["ticker"]) == 5
    assert client.put("/api/nouvelan/ticker", json={"messages": ["AFP  x"]}).status_code == 401
    login(client)
    r = client.put("/api/nouvelan/ticker", json={"messages": ["  AFP   Alerte   rouge ", "", "Reuters  Test"]})
    assert r.json()["ticker"] == ["AFP  Alerte rouge", "Reuters  Test"]
    assert client.put("/api/nouvelan/ticker", json={"messages": ["x" * 301]}).status_code == 422


def test_watch_status(client):
    with client.websocket_connect("/api/nouvelan/ws?role=admin") as admin:
        assert admin.receive_json()["watch"]["connected"] is False
        with client.websocket_connect("/api/nouvelan/ws?role=watch") as watch:
            watch.receive_json()
            assert admin.receive_json()["watch"]["connected"] is True
            watch.send_text("ping")
            watch.send_text('{"type":"watch","state":"bidon"}')
            watch.send_text('{"type":"watch","state":"morse","on_wrist":true,"battery":72}')
            w = admin.receive_json()["watch"]
            assert (w["state"], w["on_wrist"], w["battery"]) == ("morse", True, 72)
            assert watch.receive_json()["watch"]["state"] == "morse"


def test_usb_key(client, monkeypatch):
    assert client.post("/api/nouvelan/usb/1").status_code == 403  # client distant
    monkeypatch.setattr("app.main.LOCAL_HOSTS", {"testclient"})
    assert client.post("/api/nouvelan/usb/1").json()["missions"] == [True, False, False, False]
    assert client.post("/api/nouvelan/usb/5").status_code == 404


def test_force_watch(client):
    assert client.post("/api/nouvelan/watch/ring").status_code == 401
    login(client)
    assert client.post("/api/nouvelan/watch/ring").json()["watch"]["override"] == "ring"
    assert client.post("/api/nouvelan/watch/stop").json()["watch"]["override"] == "stop"
    assert client.post("/api/nouvelan/watch/bidon").status_code == 404
    client.post("/api/nouvelan/watch/ring")
    assert client.post("/api/nouvelan/missions/1", json={"done": True}).json()["watch"]["override"] is None
    # Un changement de phase rend la montre au jeu normal.
    assert client.post("/api/nouvelan/crise").json()["watch"]["override"] is None
