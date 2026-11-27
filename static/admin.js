"use strict";
const $ = (id) => document.getElementById(id);
let state = null;

function pill(el, text, cls) { el.textContent = text; el.className = "pill " + cls; }

function render() {
  if (!state) return;
  const phases = { bfm: ["Direct BFM", "warn"], intro: ["Introduction en cours", "ok"], ended: ["Salle de crise", "ok"] };
  pill($("phase"), ...phases[state.phase]);
  if (state.bfm_ready) pill($("bfm"), "En direct", "ok");
  else pill($("bfm"), "Connexion…", "warn");
  pill($("tvs"), String(state.tv_count), state.tv_count > 0 ? "ok" : "bad");
  pill($("video"), state.intro_available ? "Présente" : "Absente", state.intro_available ? "ok" : "bad");
  $("bfm-error").textContent = state.bfm_error ? "Freebox : " + state.bfm_error : "";
  $("bfm-error").classList.toggle("hidden", !state.bfm_error);
  $("start").disabled = state.phase !== "bfm" || !state.intro_available;
  $("back").disabled = state.phase === "bfm";
  $("crise").disabled = state.phase === "ended";
  renderMissions();
  renderWatch();
  if (!tickerDirty) renderTicker(state.ticker || []);
}

async function api(path, body) {
  const res = await fetch(path, { method: "POST", headers: { "Content-Type": "application/json" },
                                  body: body ? JSON.stringify(body) : undefined });
  const data = await res.json().catch(() => ({}));
  if (res.status === 401 && path !== "/api/nouvelan/auth/login") showLogin();
  if (!res.ok) throw new Error(data.detail || "Erreur " + res.status);
  return data;
}

function showLogin() { $("login").classList.remove("hidden"); $("panel").classList.add("hidden"); $("password").focus(); }
function showPanel() { $("login").classList.add("hidden"); $("panel").classList.remove("hidden"); render(); }

$("login-form").addEventListener("submit", async (e) => {
  e.preventDefault();
  $("login-error").textContent = "";
  try {
    await api("/api/nouvelan/auth/login", { password: $("password").value });
    $("password").value = "";
    showPanel();
  } catch (err) { $("login-error").textContent = err.message; }
});

async function action(path, button) {
  $("action-error").textContent = "";
  button.disabled = true;
  try { state = await api(path); render(); }
  catch (err) { $("action-error").textContent = err.message; render(); }
}
$("start").addEventListener("click", () => action("/api/nouvelan/intro/start", $("start")));
$("back").addEventListener("click", () => {
  if (confirm("Arrêter l'introduction et revenir au direct BFM ?")) action("/api/nouvelan/bfm", $("back"));
});
function renderMissions() {
  const box = $("missions");
  if (!box.children.length) {
    for (let i = 1; i <= 4; i++) {
      const row = document.createElement("div");
      row.className = "mission";
      row.innerHTML = `<span></span><button type="button"></button>`;
      row.querySelector("button").addEventListener("click", async (e) => {
        const done = !state.missions[i - 1];
        e.target.disabled = true;
        try { state = await api(`/api/nouvelan/missions/${i}`, { done }); }
        catch (err) { $("action-error").textContent = err.message; }
        render();
      });
      box.appendChild(row);
    }
  }
  (state.missions || []).forEach((done, i) => {
    const row = box.children[i];
    row.querySelector("span").textContent = done ? `✅ Clé USB ${i + 1} récupérée` : `⏳ Clé USB ${i + 1}`;
    const b = row.querySelector("button");
    b.textContent = done ? "Annuler" : "Récupérée";
    b.className = done ? "undo" : "todo";
    b.disabled = false;
  });
}

// ------------------------------------------------------------ bandeau défilant
// Chaque message est stocké « SOURCE  texte » (deux espaces) ; l'admin l'édite en deux champs.
function renderWatch() {
  const w = state.watch || {};
  pill($("watch-conn"), w.connected ? "Connectée" : "Déconnectée", w.connected ? "ok" : "bad");
  const states = { idle: ["En attente", "muted"], ringing: ["🔔 Sonne", "warn"], morse: ["〰 Morse", "ok"],
                   silent: ["Retirée, muette", "warn"], done: ["Terminée", "ok"] };
  const [label, cls] = states[w.state] || ["—", "bad"];
  pill($("watch-state"), label, cls);
  pill($("watch-wrist"), w.on_wrist ? "Oui (pouls)" : "Non", w.on_wrist ? "ok" : "warn");
  const b = w.battery;
  pill($("watch-battery"), b == null ? "—" : b + " %", b == null ? "bad" : b < 20 ? "bad" : b < 40 ? "warn" : "ok");
  const o = { ring: ["Sonnerie forcée", "warn"], stop: ["Arrêtée par l'admin", "warn"] }[w.override] || ["Aucun (jeu normal)", "muted"];
  pill($("watch-override"), ...o);
  $("watch-ring").disabled = w.override === "ring";
  $("watch-stop").disabled = w.override === "stop";
}

let tickerDirty = false;
function tickerStatus(text) { $("ticker-status").textContent = text; }
function markDirty() { tickerDirty = true; tickerStatus("Modifications non enregistrées"); }

function tickerRow(source, text) {
  const row = document.createElement("div");
  row.className = "tk";
  row.innerHTML = `<input class="src" placeholder="Source (AFP, Le Parisien…)" maxlength="40">
    <textarea placeholder="Texte du message" maxlength="250"></textarea>
    <div class="tools"><button type="button" data-a="up">↑ Monter</button><button type="button" data-a="del">✕ Supprimer</button></div>`;
  row.querySelector(".src").value = source;
  row.querySelector("textarea").value = text;
  row.addEventListener("input", markDirty);
  row.querySelector('[data-a="up"]').addEventListener("click", () => {
    if (row.previousElementSibling) { row.parentNode.insertBefore(row, row.previousElementSibling); markDirty(); }
  });
  row.querySelector('[data-a="del"]').addEventListener("click", () => { row.remove(); markDirty(); });
  return row;
}

function renderTicker(messages) {
  const box = $("ticker");
  box.innerHTML = "";
  for (const m of messages) {
    const i = m.indexOf("  ");
    box.appendChild(i > 0 ? tickerRow(m.slice(0, i), m.slice(i + 2)) : tickerRow("", m));
  }
}

$("ticker-add").addEventListener("click", () => {
  const row = tickerRow("", "");
  $("ticker").appendChild(row);
  row.querySelector(".src").focus();
  markDirty();
});
$("ticker-save").addEventListener("click", async () => {
  const messages = [...$("ticker").children].map((row) => {
    const src = row.querySelector(".src").value.trim();
    const text = row.querySelector("textarea").value.trim().replace(/\s+/g, " ");
    return text ? (src ? `${src}  ${text}` : text) : "";
  }).filter(Boolean);
  try {
    const res = await fetch("/api/nouvelan/ticker", { method: "PUT", headers: { "Content-Type": "application/json" },
                                                      body: JSON.stringify({ messages }) });
    const data = await res.json().catch(() => ({}));
    if (res.status === 401) showLogin();
    if (!res.ok) throw new Error(data.detail || "Erreur " + res.status);
    tickerDirty = false;
    state = data;
    render();
    tickerStatus(`Enregistré : ${messages.length} message(s) à l'antenne`);
  } catch (err) { tickerStatus(err.message); }
});

$("crise").addEventListener("click", () => action("/api/nouvelan/crise", $("crise")));
$("watch-ring").addEventListener("click", () => action("/api/nouvelan/watch/ring", $("watch-ring")));
$("watch-stop").addEventListener("click", () => action("/api/nouvelan/watch/stop", $("watch-stop")));
$("logout").addEventListener("click", async () => { await api("/api/nouvelan/auth/logout").catch(() => {}); showLogin(); });

function connect() {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  const ws = new WebSocket(`${proto}://${location.host}/api/nouvelan/ws?role=admin`);
  let ping = null;
  ws.onopen = () => { ping = setInterval(() => ws.send("ping"), 20000); };
  ws.onmessage = (ev) => { const msg = JSON.parse(ev.data); if (msg.type === "state") { state = msg; render(); } };
  ws.onclose = () => { clearInterval(ping); setTimeout(connect, 2000); };
}

(async () => {
  const me = await fetch("/api/nouvelan/auth/me").then((r) => r.json()).catch(() => ({}));
  me.authenticated ? showPanel() : showLogin();
  connect();
})();
