#!/usr/bin/env python3
"""Surveillant des clés USB de l'escape du Nouvel An (tourne sur le Pi, hors Docker, en root).

Toutes les secondes, repère les clés USB nouvellement branchées, les monte en lecture seule le temps de lire
`nouvelan-mission.txt` (contenu : le numéro de la mission, 1 à 4), puis prévient l'appli :
POST http://127.0.0.1:8082/api/nouvelan/usb/<n>. Une clé sans ce fichier est ignorée.
Service systemd : scripts/nouvelan-usb.service (journalctl -u nouvelan-usb).
"""

import logging
import os
import subprocess
import time
import urllib.request
from pathlib import Path

API = os.environ.get("NOUVELAN_API", "http://127.0.0.1:8082/api/nouvelan/usb/{}")
MARKER = "nouvelan-mission.txt"
MOUNT_ROOT = Path("/run/nouvelan-usb")
SYS_BLOCK = Path("/sys/block")

logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
log = logging.getLogger("nouvelan-usb")


def usb_partitions() -> dict[str, list[str]]:
    """{disque: [partitions]} des disques USB branchés (le disque lui-même s'il n'a pas de table de partitions)."""
    disks = {}
    for disk in SYS_BLOCK.glob("sd*"):
        if "/usb" not in str(disk.resolve()):
            continue
        parts = sorted(p.name for p in disk.iterdir() if p.name.startswith(disk.name) and (p / "partition").exists())
        disks[disk.name] = parts or [disk.name]
    return disks


def read_marker(dev: str) -> str | None:
    target = MOUNT_ROOT / dev
    target.mkdir(parents=True, exist_ok=True)
    try:
        subprocess.run(["mount", "-o", "ro,nosuid,nodev,noexec", f"/dev/{dev}", str(target)],
                       check=True, capture_output=True, timeout=15)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
        return None  # pas de système de fichiers lisible (partition d'amorçage, etc.)
    try:
        for f in target.iterdir():  # FAT : la casse du nom peut varier
            if f.name.lower() == MARKER:
                return f.read_text(errors="replace").strip()
        return None
    finally:
        subprocess.run(["umount", str(target)], capture_output=True, timeout=15)
        target.rmdir()


def mission_of(disk: str, parts: list[str]) -> int | None:
    for dev in parts:
        content = read_marker(dev)
        if content is None:
            continue
        digits = "".join(c for c in content if c.isdigit())
        if digits and 1 <= int(digits) <= 4:
            return int(digits)
        log.warning("%s : %s illisible (%r)", dev, MARKER, content[:40])
    return None


def notify(mission: int) -> bool:
    try:
        req = urllib.request.Request(API.format(mission), method="POST", data=b"")
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status == 200
    except OSError as err:
        log.warning("appli injoignable (%s), nouvel essai dans 2 s", err)
        return False


def main() -> None:
    seen: set[str] = set()
    pending: set[int] = set()  # missions à signaler (l'appli peut être en train de redémarrer)
    log.info("en attente des clés USB (fichier %s)", MARKER)
    while True:
        disks = usb_partitions()
        for disk in disks.keys() - seen:
            time.sleep(1)  # laisse au noyau le temps de lire la table de partitions
            parts = usb_partitions().get(disk, disks[disk])
            mission = mission_of(disk, parts)
            log.info("clé branchée : %s → %s", disk, f"mission {mission}" if mission else "pas de fichier mission")
            if mission:
                pending.add(mission)
        seen = set(disks)
        for mission in sorted(pending):
            if notify(mission):
                log.info("mission %d signalée à l'appli", mission)
                pending.discard(mission)
        time.sleep(2 if pending else 1)


if __name__ == "__main__":
    main()
