"use strict";
// TV du Nouvel An : direct BFM (HLS relayé par le Pi) puis vidéo d'introduction sur ordre de l'admin.

const HLS_URL = "/nouvelan-hls/bfm.m3u8";
const serverNow = () => Date.now() / 1000 + clockOffset;
const live = document.getElementById("live");
const intro = document.getElementById("intro");
const notice = document.getElementById("notice");
const soundBtn = document.getElementById("sound");

let state = null;
let clockOffset = 0;   // heure serveur - heure locale (secondes)
let hls = null;
let liveRetry = null;
let soundBlocked = false;
let introKey = null;
let pageVersion = null;  // version des fichiers statiques au chargement de la page   // intro_started_at de la vidéo en cours

function say(text) { notice.textContent = text || ""; notice.classList.toggle("hidden", !text); }

// Lecture avec le son ; si le navigateur l'interdit (hors appli TV), on coupe le son et on propose un bouton.
async function playWithSound(video) {
  video.muted = soundBlocked;
  try {
    await video.play();
  } catch (err) {
    if (err && err.name === "NotAllowedError" && !video.muted) {
      soundBlocked = true;
      soundBtn.classList.remove("hidden");
      video.muted = true;
      try { await video.play(); } catch (_) { /* rien */ }
    }
  }
}
soundBtn.addEventListener("click", () => {
  soundBlocked = false;
  soundBtn.classList.add("hidden");
  for (const v of [live, intro]) { if (!v.classList.contains("hidden")) { v.muted = false; v.play().catch(() => {}); } }
});

// ------------------------------------------------------------------ direct BFM
// Appli « TV Nouvel An » : le direct passe par le lecteur natif d'Android (objet NouvelAnTv).
// Seulement sur Android < 10 (Mi Box) : sur le Google TV Streamer (Android 14), l'ancien MediaPlayer n'a plus de
// décodeur vidéo pour le HLS (son sans image), alors que sa WebView récente décode très bien le flux avec hls.js.
const ANDROID = Number((navigator.userAgent.match(/Android (\d+)/) || [])[1] || 0);
const NATIVE_APP = typeof window.NouvelAnTv !== "undefined" && ANDROID > 0 && ANDROID < 10;
let nativeLiveOn = false;
window.nativeLiveState = (s) => {
  if (!state || state.phase !== "bfm") return;
  say(s === "playing" ? "" : "Connexion au direct…");
};

function stopLive() {
  if (NATIVE_APP && nativeLiveOn) { nativeLiveOn = false; NouvelAnTv.stopLive(); }
  clearTimeout(liveRetry);
  if (hls) { hls.destroy(); hls = null; }
  live.pause();
  live.removeAttribute("src");
  live.load();
  live.classList.add("hidden");
}

// Lecteur natif en priorité : il passe par le décodeur matériel de la box, seul capable de lire
// le H.264 entrelacé de la TNT (BFM est en 1080i/576i). hls.js (MSE) ne sert qu'en secours.
const NATIVE_HLS = live.canPlayType("application/vnd.apple.mpegurl") !== "";
let lastLiveTime = -1;
let frozenSince = 0;
let liveStartedAt = 0;

function retryLive() {
  stopLive();
  liveRetry = setTimeout(() => { if (state && state.phase === "bfm") startLive(); }, 3000);
}

function startLive() {
  if (NATIVE_APP) {
    if (!nativeLiveOn) { nativeLiveOn = true; NouvelAnTv.playLive(new URL(HLS_URL, location.href).href); }
    return;
  }
  live.classList.remove("hidden");
  if (hls || live.getAttribute("src")) return;
  frozenSince = 0;
  liveStartedAt = Date.now();
  // hls.js d'abord : le HLS « natif » de Chrome sur Android repasse par MediaPlayer, sans image sur Android 14.
  if (window.Hls && Hls.isSupported()) {
    hls = new Hls({ liveSyncDurationCount: 3, liveMaxLatencyDurationCount: 8, maxBufferLength: 20,
                    manifestLoadingMaxRetry: 10, levelLoadingMaxRetry: 10, fragLoadingMaxRetry: 10 });
    hls.on(Hls.Events.MANIFEST_PARSED, () => playWithSound(live));
    hls.on(Hls.Events.ERROR, (_e, data) => {
      if (!data.fatal) return;
      if (data.type === Hls.ErrorTypes.MEDIA_ERROR) { hls.recoverMediaError(); return; }
      retryLive();
    });
    hls.loadSource(HLS_URL + "?t=" + Date.now());
    hls.attachMedia(live);
  } else if (NATIVE_HLS) {
    // Pas de paramètre dans l'URL : Android ne reconnaît le HLS que si elle finit par .m3u8.
    live.src = HLS_URL;
    playWithSound(live);
  } else {
    say("Ce navigateur ne sait pas lire le direct");
  }
}
// Android émet parfois « error » sans erreur réelle (live.error nul) au lancement : on l'ignore,
// le chien de garde ci-dessous s'occupe des vrais blocages.
live.addEventListener("error", () => {
  if (state && state.phase === "bfm" && live.getAttribute("src") && live.error) retryLive();
});

// Chien de garde : direct figé (ffmpeg relancé côté Pi, Wi-Fi…) pendant 12 s -> on recharge le flux.
// Au démarrage, le lecteur natif d'Android met 10 à 20 s à se lancer : on lui laisse 30 s.
setInterval(() => {
  if (!state || state.phase !== "bfm") return;
  if (hls && hls.liveSyncPosition && live.currentTime < hls.liveSyncPosition - 10) live.currentTime = hls.liveSyncPosition;
  const playing = live.getAttribute("src") || hls;
  if (!playing) return;
  if (live.currentTime !== lastLiveTime) { lastLiveTime = live.currentTime; frozenSince = 0; }
  else if (!frozenSince) frozenSince = Date.now();
  else if (Date.now() - frozenSince > 12000 && Date.now() - liveStartedAt > 30000 && state.bfm_ready) { frozenSince = 0; retryLive(); }
  if (!live.paused && live.readyState >= 3) say("");
}, 2000);

// ---------------------------------------------------------------- introduction
// Séquence calée sur intro_started_at (une TV rechargée reprend au bon endroit, les deux TV restent synchrones) :
//   0 → PRE s       logo Anonymous
//   PRE → PRE+D     vidéo d'introduction (D = sa durée)
//   + POST s        carte NFP « Nous sommes légion » + compte à rebours
//   puis            salle de crise (POST intro-ended)
const PRE = 5, POST = 10;
const pre = document.getElementById("pre");
const post = document.getElementById("post");
const postCd = document.getElementById("post-cd");
let introTimers = [];

// Sous-titres de la vidéo (static/intro/sous-titres.json, calés par scripts/align-subtitles.py).
const subs = document.getElementById("subs");
const subsText = subs.querySelector("span");
let cues = [];
fetch("/nouvelan-static/intro/sous-titres.json").then((r) => r.json()).then((c) => { cues = c; }).catch(() => {});
setInterval(() => {
  if (intro.classList.contains("hidden")) { subs.classList.add("hidden"); return; }
  subs.classList.remove("hidden");
  const t = intro.currentTime;
  const cue = cues.find((c) => t >= c.start && t < c.end);
  const text = cue ? cue.text : "";
  if (subsText.textContent !== text) subsText.textContent = text;
}, 100);
let cdTimer = null;

const elapsedIntro = () => serverNow() - state.intro_started_at;
function later(fn, s) { introTimers.push(setTimeout(fn, Math.max(0, s) * 1000)); }
function clearIntroTimers() { introTimers.forEach(clearTimeout); introTimers = []; clearInterval(cdTimer); cdTimer = null; }

function startIntro() {
  if (introKey === state.intro_started_at) return;
  introKey = state.intro_started_at;
  clearIntroTimers();
  stopLive();
  say("");
  if (!state.intro_available) { say("Vidéo d'introduction introuvable sur le Raspberry"); return; }
  intro.src = state.intro_url;  // préchargée pendant le logo
  intro.load();
  const t = elapsedIntro();
  if (t < PRE) {
    pre.classList.remove("hidden");
    later(playIntroVideo, PRE - t);
  } else {
    playIntroVideo();
  }
}

function playIntroVideo() {
  pre.classList.add("hidden");
  intro.classList.remove("hidden");
  const seek = () => {
    const pos = elapsedIntro() - PRE;
    if (isFinite(intro.duration) && pos >= intro.duration) { showPost(); return; }
    if (pos > 2) intro.currentTime = pos;
    playWithSound(intro);
  };
  if (intro.readyState >= 1) seek(); else intro.onloadedmetadata = seek;
}

function showPost() {
  if (!post.classList.contains("hidden")) return;
  intro.pause();
  intro.classList.add("hidden");
  post.classList.remove("hidden");
  const tick = () => {
    const r = Math.max(0, Math.floor(state.countdown_target - serverNow()));
    const p2 = (n) => String(n).padStart(2, "0");
    postCd.textContent = `${p2(Math.floor(r / 3600))}:${p2(Math.floor(r / 60) % 60)}:${p2(r % 60)}`;
  };
  tick();
  cdTimer = setInterval(tick, 250);
  const end = isFinite(intro.duration) ? PRE + intro.duration + POST - elapsedIntro() : POST;
  later(introFinished, Math.min(POST, end));
}

function introFinished() {
  fetch("/api/nouvelan/tv/intro-ended", { method: "POST" }).catch(() => {});
}
intro.addEventListener("ended", showPost);
intro.addEventListener("error", () => { if (state && state.phase === "intro" && intro.getAttribute("src")) say("Lecture de la vidéo impossible"); });

function stopIntro() {
  introKey = null;
  clearIntroTimers();
  intro.onloadedmetadata = null;
  intro.pause();
  intro.removeAttribute("src");
  intro.load();
  for (const el of [intro, pre, post]) el.classList.add("hidden");
}

// ------------------------------------------------------------------- rendu
function render() {
  if (state.phase === "ended") Crise.show(state, serverNow);
  else Crise.hide();
  if (state.phase === "bfm") {
    stopIntro();
    if (state.bfm_ready) startLive();
    else if (!hls && !nativeLiveOn) say("Connexion au direct…");
  } else if (state.phase === "intro") {
    startIntro();
  } else {
    stopLive();
    stopIntro();
    say("");
  }
}

// --------------------------------------------------------------- WebSocket
function connect() {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  const ws = new WebSocket(`${proto}://${location.host}/api/nouvelan/ws?role=tv`);
  let ping = null;
  ws.onopen = () => { ping = setInterval(() => ws.send("ping"), 20000); };
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data);
    if (msg.type !== "state") return;
    // Nouveau déploiement des pages sur le Pi : la TV se recharge d'elle-même (elle reprend au bon endroit).
    if (pageVersion === null) pageVersion = msg.version;
    else if (msg.version && msg.version !== pageVersion) { location.reload(); return; }
    clockOffset = msg.server_time - Date.now() / 1000;
    state = msg;
    render();
  };
  ws.onclose = () => { clearInterval(ping); setTimeout(connect, 2000); };
}

say("Connexion…");
connect();
