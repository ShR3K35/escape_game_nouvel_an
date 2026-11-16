"""Synthèse Piper phrase par phrase (une ligne du texte = une phrase), assemblée avec un silence entre chaque.

On n'utilise pas la ligne de commande `piper` : après un bloc de phonèmes [[ … ]], elle synthétise
la suite du texte en charabia (constaté avec piper-tts 1.3.0). Phrase par phrase, chaque bloc reste isolé.
Usage : python piper_lines.py MODELE.onnx TEXTE.txt SORTIE.wav [length_scale] [silence_s]
"""
import sys
import wave

from piper import PiperVoice, SynthesisConfig

model, text_path, out_path = sys.argv[1:4]
length_scale = float(sys.argv[4]) if len(sys.argv) > 4 else 1.0
silence = float(sys.argv[5]) if len(sys.argv) > 5 else 0.7

voice = PiperVoice.load(model)
config = SynthesisConfig(length_scale=length_scale)
rate = voice.config.sample_rate
with wave.open(out_path, "wb") as out:
    out.setnchannels(1)
    out.setsampwidth(2)
    out.setframerate(rate)
    for line in open(text_path, encoding="utf-8"):
        if not line.strip():
            continue
        for chunk in voice.synthesize(line.strip(), config):
            # Un point dans un bloc [[ … ]] crée une « phrase » vide derrière lui, que Piper rend par
            # un claquement de ~0,1 s : on ignore ces micro-morceaux.
            if len(chunk.audio_int16_array) < 0.25 * rate:
                continue
            out.writeframes(chunk.audio_int16_bytes)
        out.writeframes(b"\x00\x00" * int(rate * silence))
