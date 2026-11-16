#!/usr/bin/env bash
# Discours « Anonymous » : texte audio/anonymous-discours.txt -> media/audio/anonymous-discours.{wav,mp3}
# Voix Piper fr_FR-tom-medium (libre, hors ligne), puis grave + robot (phase figée) + écho + fond sourd.
# Une ligne du texte = une phrase (0,45 s de silence entre deux). Installe Piper dans .tts/ au premier lancement.
set -euo pipefail
cd "$(dirname "$0")/.."
W=.tts; OUT=media/audio; mkdir -p "$W/voice" "$OUT"
[[ -x $W/.venv/bin/piper ]] || { uv venv -q "$W/.venv" && uv pip install -q -p "$W/.venv" piper-tts==1.3.0; }
for f in fr_FR-tom-medium.onnx fr_FR-tom-medium.onnx.json; do
  [[ -s $W/voice/$f ]] || curl -sSL -o "$W/voice/$f" "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/fr/fr_FR/tom/medium/$f"
done
# Phrase par phrase (voir scripts/piper_lines.py) : « Anonymous » est écrit en phonèmes [[ anonimˈus. ]]
# pour être dit à l'anglaise avec l'accent français, sans liaison (« nous sommes | anonimousse »).
"$W/.venv/bin/python" scripts/piper_lines.py "$W/voice/fr_FR-tom-medium.onnx" audio/anonymous-discours.txt "$W/voix-brute.wav" 0.98 0.45
# Piper sort du 44,1 kHz : asetrate doit partir de 44100 (sinon voix 2x plus lente et inintelligible).
D=$(python3 -c "print(round($(soxi -D $W/voix-brute.wav)+5,2))"); F=$(python3 -c "print($D-3)")
ffmpeg -hide_banner -loglevel error -y -i "$W/voix-brute.wav" \
 -f lavfi -i "anoisesrc=color=brown:amplitude=0.05:sample_rate=44100:duration=$D" \
 -f lavfi -i "sine=frequency=55:sample_rate=44100:duration=$D" \
 -f lavfi -i "sine=frequency=82.5:sample_rate=44100:duration=$D" \
 -filter_complex "
 [0]asetrate=44100*0.84,aresample=44100,atempo=1/0.84,adelay=2000:all=1,apad=pad_dur=3,asplit=2[v1][v2];
 [v1]afftfilt=real='hypot(re,im)':imag='0':win_size=1024:overlap=0.75[robot];
 [robot][v2]amix=inputs=2:weights='0.6 0.4':normalize=0,highpass=f=70,lowpass=f=7500,
   equalizer=f=140:t=q:w=1:g=4,acompressor=threshold=0.12:ratio=4:attack=5:release=120:makeup=2,
   aecho=0.8:0.5:45|90:0.25|0.15[voice];
 [1]lowpass=f=300,volume=0.35[noise];
 [2]volume=0.05[d1];[3]volume=0.03,tremolo=f=0.15:d=0.7[d2];
 [noise][d1][d2]amix=inputs=3:normalize=0,afade=t=in:d=2,afade=t=out:st=$F:d=3[bed];
 [voice][bed]amix=inputs=2:weights='1 0.6':normalize=0,atrim=0:$D,loudnorm=I=-16:TP=-1.5:LRA=11,aresample=44100[out]" \
 -map "[out]" -ac 2 -c:a pcm_s16le "$OUT/anonymous-discours.wav"
ffmpeg -hide_banner -loglevel error -y -i "$OUT/anonymous-discours.wav" -c:a libmp3lame -b:a 192k "$OUT/anonymous-discours.mp3"
echo "Créé : $OUT/anonymous-discours.mp3"
