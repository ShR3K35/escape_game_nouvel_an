"""Relais du direct BFM TV : RTSP Freebox -> HLS (ffmpeg), lu par la page TV avec hls.js.

La vidéo H.264 est recopiée telle quelle (aucun décodage, quelques % de CPU sur le Pi 3).
Le son est réencodé en AAC-LC : la piste AAC de la Freebox n'est pas toujours en ADTS,
ce qui donne un son muet ou saccadé dans certains navigateurs.
"""

import asyncio
import logging
import shutil
import time
from collections import deque
from collections.abc import Awaitable, Callable
from pathlib import Path

log = logging.getLogger("nouvelan.stream")

PLAYLIST = "bfm.m3u8"
STALE_SECONDS = 12  # playlist non mise à jour depuis ce délai -> ffmpeg relancé


def ffmpeg_command(url: str, out_dir: Path) -> list[str]:
    return [
        "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
        "-rtsp_transport", "udp", "-timeout", "10000000",
        "-i", url,
        "-map", "0:v:0", "-map", "0:a:0",
        "-c:v", "copy",
        "-c:a", "aac", "-b:a", "128k", "-ac", "2",
        "-f", "hls", "-hls_time", "2", "-hls_list_size", "6",
        "-hls_flags", "delete_segments+omit_endlist+temp_file",
        "-hls_segment_filename", str(out_dir / "seg_%06d.ts"),
        str(out_dir / PLAYLIST),
    ]


class BfmRelay:
    def __init__(self, url: str, out_dir: Path, on_change: Callable[[], Awaitable[None]]):
        self.url = url
        self.out_dir = out_dir
        self.on_change = on_change
        self.wanted = False
        self.ready = False
        self.last_error = ""
        self._proc: asyncio.subprocess.Process | None = None
        self._task: asyncio.Task | None = None
        self._started_at = 0.0
        self._stderr: deque[str] = deque(maxlen=20)
        self._drain: asyncio.Task | None = None

    @property
    def playlist(self) -> Path:
        return self.out_dir / PLAYLIST

    def start(self) -> None:
        self.wanted = True
        if self._task is None or self._task.done():
            self._task = asyncio.create_task(self._supervise())

    async def stop(self) -> None:
        self.wanted = False
        await self._kill()
        await self._set_ready(False)

    async def shutdown(self) -> None:
        await self.stop()
        if self._task:
            self._task.cancel()

    async def _kill(self) -> None:
        proc, self._proc = self._proc, None
        if proc and proc.returncode is None:
            proc.terminate()
            try:
                await asyncio.wait_for(proc.wait(), 5)
            except TimeoutError:
                proc.kill()
                await proc.wait()

    def _clean(self) -> None:
        self.out_dir.mkdir(parents=True, exist_ok=True)
        for child in self.out_dir.iterdir():
            if child.is_dir():
                shutil.rmtree(child, ignore_errors=True)
            else:
                child.unlink(missing_ok=True)

    async def _set_ready(self, value: bool) -> None:
        if value != self.ready:
            self.ready = value
            log.info("direct BFM %s", "prêt" if value else "indisponible")
            await self.on_change()

    def _playlist_fresh(self) -> bool:
        try:
            st = self.playlist.stat()
        except FileNotFoundError:
            return False
        if time.time() - st.st_mtime > STALE_SECONDS:
            return False
        return self.playlist.read_text().count("#EXTINF") >= 3

    async def _read_stderr(self, proc: asyncio.subprocess.Process) -> None:
        # Vide le tube en continu : sinon ffmpeg, très bavard au démarrage, finit bloqué.
        assert proc.stderr is not None
        async for raw in proc.stderr:
            line = raw.decode(errors="replace").strip()
            if line and "PPS" not in line and "no frame" not in line and "slice_header" not in line:
                self._stderr.append(line)

    async def _supervise(self) -> None:
        while self.wanted:
            if self._proc is None or self._proc.returncode is not None:
                if self._proc is not None:
                    if self._drain:
                        await asyncio.wait([self._drain], timeout=2)
                    last = self._stderr[-1] if self._stderr else ""
                    self.last_error = last or f"ffmpeg terminé (code {self._proc.returncode})"
                    log.warning("ffmpeg arrêté : %s", self.last_error)
                    await self._set_ready(False)
                    await asyncio.sleep(3)
                    if not self.wanted:
                        break
                self._clean()
                try:
                    self._proc = await asyncio.create_subprocess_exec(
                        *ffmpeg_command(self.url, self.out_dir),
                        stdin=asyncio.subprocess.DEVNULL,
                        stdout=asyncio.subprocess.DEVNULL,
                        stderr=asyncio.subprocess.PIPE,
                    )
                except FileNotFoundError:
                    self.last_error = "ffmpeg introuvable"
                    log.error(self.last_error)
                    await asyncio.sleep(10)
                    continue
                self._started_at = time.monotonic()
                self._stderr.clear()
                self._drain = asyncio.create_task(self._read_stderr(self._proc))
                log.info("ffmpeg démarré (pid %s)", self._proc.pid)
            fresh = self._playlist_fresh()
            if fresh:
                self.last_error = ""
            elif self.ready or time.monotonic() - self._started_at > 30:
                # Le direct s'est figé (Wi-Fi, Freebox) : on relance ffmpeg.
                log.warning("direct BFM figé, relance de ffmpeg")
                self.last_error = "flux figé, reconnexion"
                await self._kill()
                await self._set_ready(False)
                continue
            await self._set_ready(fresh)
            await asyncio.sleep(1)
