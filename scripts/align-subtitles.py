"""Cale les sous-titres (une ligne = un sous-titre) sur les horodatages des mots reconnus par Whisper.

Usage : python scripts/align-subtitles.py audio/sous-titres-intro.txt words.json static/intro/sous-titres.json
words.json : [{"w": mot, "s": début, "e": fin}, …] (faster-whisper, word_timestamps=True).
"""
import difflib, json, re, sys, unicodedata

def tokens(text):
    t = unicodedata.normalize("NFD", text.lower())
    t = "".join(c for c in t if unicodedata.category(c) != "Mn")
    return re.findall(r"[a-z0-9]+", t)

lines = [l.strip() for l in open(sys.argv[1], encoding="utf-8") if l.strip()]
words = json.load(open(sys.argv[2], encoding="utf-8"))
ref, owner = [], []
for i, l in enumerate(lines):
    for tok in tokens(l):
        ref.append(tok); owner.append(i)
hyp, times = [], []
for w in words:
    for tok in tokens(w["w"]):
        hyp.append(tok); times.append((w["s"], w["e"]))

timed = {}
for a, b, n in difflib.SequenceMatcher(None, ref, hyp, autojunk=False).get_matching_blocks():
    for k in range(n):
        timed[a + k] = times[b + k]

cues = []
for i, l in enumerate(lines):
    t = [timed[j] for j in range(len(ref)) if owner[j] == i and j in timed]
    if not t:
        sys.exit(f"Aucun mot reconnu pour : {l}")
    cues.append({"start": t[0][0], "end": t[-1][1], "text": l})
for i, c in enumerate(cues):  # léger avancement, et reste affiché jusqu'au suivant (au plus 0,8 s de plus)
    c["start"] = round(max(0, c["start"] - 0.15), 2)
    nxt = cues[i + 1]["start"] - 0.15 if i + 1 < len(cues) else c["end"] + 1.5
    c["end"] = round(min(nxt, c["end"] + 0.8), 2)
json.dump(cues, open(sys.argv[3], "w", encoding="utf-8"), ensure_ascii=False, indent=1)
for c in cues:
    print(f'{c["start"]:6.2f} {c["end"]:6.2f}  {c["text"]}')
