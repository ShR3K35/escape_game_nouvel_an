"""Animation « machine à sous » : image A (SOUS CANAPE COFFRE MAIL) -> rouleaux qui tournent -> image B
(DERRIÈRE TÉLÉ BOITE ENVELOPPE) avec effet brillant. Écrit des images brutes RGB sur stdout + un WAV."""
import math, random, sys, wave
import numpy as np
from PIL import Image, ImageFilter

FPS = 60
A = np.asarray(Image.open("a.png").convert("RGB")).astype(np.float32)
B = np.asarray(Image.open("b.png").convert("RGB")).astype(np.float32)
H, W, _ = A.shape
Y0, Y1 = 405, 623
REELS = [(340, 549), (595, 829), (872, 1103), (1140, 1363)]
START = 1.0                      # départ des rouleaux
STOPS = [3.0, 4.0, 5.0, 6.0]     # arrêt du rouleau 1, puis une seconde après pour chacun
FLASH = 6.45                     # apparition de l'image finale
TOTAL = 10.5
DECEL = 0.7

# 8 mots disponibles : 0-3 = image A, 4-7 = image B (découpés dans la fenêtre du rouleau d'origine)
cells_src = [A[Y0:Y1, x0:x1] for x0, x1 in REELS] + [B[Y0:Y1, x0:x1] for x0, x1 in REELS]
h = Y1 - Y0

def fit(img, w):
    return np.asarray(Image.fromarray(img.astype(np.uint8)).resize((w, h), Image.LANCZOS)).astype(np.float32)

rng = random.Random(7)
reels = []
for i, (x0, x1) in enumerate(REELS):
    w = x1 - x0
    cells = np.stack([fit(c, w) for c in cells_src])
    T = STOPS[i]
    t0 = START + 0.12 * i          # démarrage légèrement décalé, plus naturel
    # profil : recul 0,25 s, accélération 0,35 s, vitesse constante, freinage « easeOutBack » de 0,7 s
    c1 = 1.1; c3 = c1 + 1; slope0 = 3 * c3 - 2 * c1
    k = 0.175 + (T - DECEL) - (t0 + 0.6) + DECEL / slope0
    N = round((14 * k - 0.12))      # nombre entier de cases parcourues (~14 cases/s)
    v = (N + 0.12) / k
    seq = [i]
    while len(seq) < N + 3:
        c = rng.randrange(8)
        if c != seq[-1] and c not in (i, 4 + i) or (len(seq) > 3 and c != seq[-1] and rng.random() < .15):
            seq.append(c)
    seq[N] = 4 + i
    if seq[N - 1] == 4 + i: seq[N - 1] = (i + 1) % 4
    if seq[N + 1] == 4 + i: seq[N + 1] = (i + 2) % 4
    reels.append(dict(x0=x0, x1=x1, cells=cells, seq=np.array(seq), t0=t0, T=T, v=v, N=N, c1=c1, c3=c3))

def pos(r, t):
    t0, T, v, N = r["t0"], r["T"], r["v"], r["N"]
    if t <= t0: return 0.0
    if t <= t0 + 0.25: return -0.12 * math.sin(math.pi / 2 * (t - t0) / 0.25)
    if t <= t0 + 0.6:
        tau = t - t0 - 0.25; a = v / 0.35
        return -0.12 + 0.5 * a * tau * tau
    s1 = -0.12 + 0.5 * v * 0.35
    if t <= T - DECEL: return s1 + v * (t - t0 - 0.6)
    if t >= T: return float(N)
    sa = s1 + v * (T - DECEL - t0 - 0.6)
    u = (t - (T - DECEL)) / DECEL - 1
    f = 1 + r["c3"] * u ** 3 + r["c1"] * u ** 2
    return sa + (N - sa) * f

def window(r, s):
    cells, seq = r["cells"], r["seq"]
    y = np.arange(h, dtype=np.float32)
    p = s + (h / 2 - y) / h
    k = np.floor(p + 0.5).astype(int)
    row = np.clip(((k + 0.5 - p) * h).astype(int), 0, h - 1)
    ids = seq[np.clip(k, 0, len(seq) - 1)]
    return cells[ids, row]                       # (h, w, 3)

ys = (np.arange(h) - h / 2) / (h / 2)
shade_profile = (1 - 0.6 * ys ** 2)[:, None, None]

# effet brillant : halo (bloom) de l'image finale
def bloom(img, radius):
    small = Image.fromarray(img.astype(np.uint8)).resize((W // 4, H // 4), Image.BILINEAR)
    small = small.filter(ImageFilter.GaussianBlur(radius / 4))
    big = np.asarray(small.resize((W, H), Image.BILINEAR)).astype(np.float32)
    return np.clip(big - 90, 0, 255) * 1.6       # seules les zones lumineuses rayonnent
B_BLOOM = bloom(B, 40)
yy, xx = np.mgrid[0:H, 0:W]
center = (840, 370)                               # le cadenas au-dessus des rouleaux
dist = np.sqrt((xx - center[0]) ** 2 + ((yy - center[1]) * 1.2) ** 2)
RADIAL = np.clip(1 - dist / 900, 0, 1)[..., None] ** 2 * np.array([255, 220, 150], np.float32)

def frame(t):
    if t < FLASH:
        img = A.copy()
        for r in reels:
            samples = [pos(r, t - j / FPS * 0.6 / 6) for j in range(6)]
            speed = abs(samples[0] - samples[-1]) * FPS / (0.6 * 5 / 6)
            win = np.mean([window(r, s) for s in samples], axis=0)
            shade = 1 - (1 - shade_profile) * min(1, speed / 6)
            win = win * shade
            # petit éclat sur le rouleau qui vient de s'arrêter
            dt = t - r["T"]
            if 0 <= dt < 0.45: win = win + 70 * math.exp(-dt / 0.12)
            img[Y0:Y1, r["x0"]:r["x1"]] = win
        return img
    # transition vers l'image finale : fondu + flash radial + halo qui retombe
    u = t - FLASH
    mix = min(1, u / 0.5)
    base = A.copy()
    for r in reels:
        base[Y0:Y1, r["x0"]:r["x1"]] = window(r, r["N"])
    img = base * (1 - mix) + B * mix
    flash = math.exp(-((u - 0.18) / 0.22) ** 2)
    glow = 0.9 * math.exp(-u / 0.6) + 0.10 * math.sin(u * 2 * math.pi / 1.8) ** 2
    img = img + B_BLOOM * glow * mix + RADIAL * 0.8 * flash
    return img

# ------------------------------------------------------------------ son
SR = 48000
audio = np.zeros(int(TOTAL * SR) + SR, np.float32)
def add(sig, t, gain=1.0):
    i = int(t * SR); audio[i:i + len(sig)] += sig[: len(audio) - i] * gain
tt = lambda d: np.arange(int(d * SR)) / SR
nrng = np.random.default_rng(1)
click = (nrng.standard_normal(int(0.012 * SR)) * np.exp(-tt(0.012) / 0.002)).astype(np.float32)
click += 0.6 * np.sin(2 * np.pi * 2400 * tt(0.012)) * np.exp(-tt(0.012) / 0.003)
def bell(f, d=1.6):
    x = tt(d)
    s = sum(a * np.sin(2 * np.pi * f * m * x) * np.exp(-x / (d * dk)) for m, a, dk in ((1, 1, .35), (2.0, .5, .2), (3.01, .3, .12), (4.2, .2, .08)))
    return (s * np.minimum(1, x / 0.003)).astype(np.float32)
thump = (np.sin(2 * np.pi * 90 * tt(0.18)) * np.exp(-tt(0.18) / 0.05)).astype(np.float32)
for r in reels:
    last = None
    for n in range(int(r["t0"] * SR / 400), int(r["T"] * SR / 400) + 1):
        t = n * 400 / SR
        c = math.floor(pos(r, t) + 0.5)
        if last is not None and c != last: add(click, t, 0.10)
        last = c
for i, r in enumerate(reels):
    add(thump, r["T"], 0.5); add(bell([1046.5, 1174.7, 1318.5, 1568.0][i]), r["T"], 0.22)
for j, f in enumerate([1568.0, 2093.0, 2637.0, 3136.0, 4186.0]):
    add(bell(f, 2.2), FLASH + 0.05 + j * 0.07, 0.16)
sh = nrng.standard_normal(int(2.5 * SR)).astype(np.float32)
sh = np.convolve(sh, np.ones(4) / 4, "same") - np.convolve(sh, np.ones(40) / 40, "same")   # bruissement aigu
add(sh * np.exp(-tt(2.5) / 0.8) * np.minimum(1, tt(2.5) / 0.05), FLASH, 0.12)
audio = audio[: int(TOTAL * SR)]
audio /= max(1e-6, np.abs(audio).max()) / 0.8
with wave.open("slot.wav", "wb") as wf:
    wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(SR)
    wf.writeframes((audio * 32767).astype(np.int16).tobytes())

out = sys.stdout.buffer
for n in range(int(TOTAL * FPS)):
    out.write(np.clip(frame(n / FPS), 0, 255).astype(np.uint8).tobytes())
