"use strict";
// Salle de crise (après la vidéo d'introduction) : 11 écrans animés posés sur salle-de-crise.jpg.
// API : Crise.show(state, now) / Crise.update(state) / Crise.hide()   — now() = heure serveur en secondes.

(function () {
  const GEO = window.CRISE_GEO;
  const SVGNS = "http://www.w3.org/2000/svg";
  // Position des écrans dans l'image (en % ; mesurée sur les aplats de couleur de l'image d'origine).
  const SCREENS = {
    tv1: [21.65, 13.1, 9.75, 9.4], tv2: [21.7, 23.2, 9.7, 9.2], tv3: [21.7, 33.1, 9.7, 8.85], tv4: [21.7, 42.65, 9.7, 9.2],
    tv5: [32.35, 13.2, 24.75, 19.9], tv6: [57.45, 13.2, 24.55, 19.8], tv7: [32.35, 33.95, 24.85, 17.9], tv8: [57.5, 33.85, 24.55, 17.9],
    tv9: [82.75, 13.0, 13.25, 12.45], tv10: [82.75, 26.2, 13.3, 12.25], tv11: [82.8, 39.15, 13.3, 12.65],
  };
  const CAMS = [
    ["01", "TOUR EIFFEL", "cam-tour-eiffel.jpg"], ["02", "ARC DE TRIOMPHE", "cam-arc-de-triomphe.jpg"],
    ["03", "NOTRE-DAME", "cam-notre-dame.jpg"], ["04", "LOUVRE", "cam-louvre.jpg"],
  ];
  const CLOCKS = [["tv9", "NEW YORK", "America/New_York"], ["tv10", "LONDRES", "Europe/London"], ["tv11", "PÉKIN", "Asia/Shanghai"]];
  // Ordre d'apparition des alertes sur la carte de France : Paris en dernier, juste avant minuit.
  const CITY_ORDER = ["Strasbourg", "Marseille", "Brest", "Lyon", "Lille", "Bordeaux", "Nice", "Toulouse", "Rennes", "Grenoble",
    "Montpellier", "Ajaccio", "Metz", "Nantes", "Perpignan", "Dijon", "Le Havre", "Clermont-Ferrand", "Reims", "Tours",
    "Toulon", "Limoges", "Besançon", "Pau", "Caen", "Avignon", "Rouen", "La Rochelle", "Nancy", "Poitiers", "Orléans", "Paris"];

  let root = null, state = null, now = () => Date.now() / 1000, timer = null;
  const moverAnims = []; // [élément, images clés, options] des points mobiles de la carte du monde
  let movers = [];
  const el = {};
  let shownCities = 0;
  const cityTimes = {};

  function h(tag, attrs, html) {
    const e = document.createElement(tag);
    for (const k in attrs || {}) e.setAttribute(k, attrs[k]);
    if (html !== undefined) e.innerHTML = html;
    return e;
  }
  function s(tag, attrs) {
    const e = document.createElementNS(SVGNS, tag);
    for (const k in attrs || {}) e.setAttribute(k, attrs[k]);
    return e;
  }
  const pad = (n) => String(n).padStart(2, "0");

  function screen(id, cls) {
    const [l, t, w, hh] = SCREENS[id];
    const d = h("div", { class: "screen " + cls, style: `left:${l}%;top:${t}%;width:${w}%;height:${hh}%` });
    el.room.appendChild(d);
    return d;
  }

  // ------------------------------------------------------------------ construction
  function build() {
    root = document.getElementById("crise");
    el.room = h("div", { class: "room" });
    root.appendChild(el.room);

    el.camTimes = CAMS.map(([num, name, img], i) => {
      const d = screen("tv" + (i + 1), "cam");
      d.appendChild(h("img", { src: "/nouvelan-static/crise/" + img, alt: "" }));
      // Lignes de balayage intégrées aux JPEG : une couche en mix-blend-mode coûtait trop cher à la box.
      d.appendChild(h("div", { class: "flicker" }));
      d.appendChild(h("div", { class: "osd top" }, `<span>CAM ${num} · ${name}</span><span class="rec">● REC</span>`));
      const b = h("div", { class: "osd bottom" });
      d.appendChild(b);
      return b;
    });

    const cd = screen("tv5", "countdown");
    cd.innerHTML = '<div class="title">PROTOCOLE RÉVOLUTION DU NOUVEL AN</div><div class="digits">--:--:--</div>'
      + '<div class="sub">TEMPS RESTANT AVANT MINUIT</div><div class="bar"><i></i></div>';
    el.countdown = cd;
    el.digits = cd.querySelector(".digits");
    el.bar = cd.querySelector(".bar i");

    const ms = screen("tv6", "missions");
    ms.appendChild(h("div", { class: "head" }, '<span>STATUT DES MISSIONS</span><b>0 / 4</b>'));
    el.missionCount = ms.querySelector(".head b");
    el.missions = [1, 2, 3, 4].map((n) => {
      const m = h("div", { class: "mission" }, `<span class="icon">${n}</span><span class="text"></span><span class="state"></span>`);
      ms.appendChild(m);
      return m;
    });

    buildWorld(screen("tv7", "map world"));
    buildFrance(screen("tv8", "map france"));

    const tk = h("div", { class: "ticker" }, '<div class="flag"><i></i>FLASH INFO</div><div class="view"><div class="track"></div></div>');
    el.room.appendChild(tk);
    el.tickerView = tk.querySelector(".view");
    el.tickerTrack = tk.querySelector(".track");

    el.clocks = CLOCKS.map(([id, city, tz]) => {
      const d = screen(id, "clock");
      d.innerHTML = `<div class="city">${city}</div><div class="time">--:--:--</div><div class="date"></div>`;
      return { tz, time: d.querySelector(".time"), date: d.querySelector(".date") };
    });
  }

  function graticule(svg, w, hh, step) {
    for (let x = step; x < w; x += step) svg.appendChild(s("line", { class: "grid", x1: x, y1: 0, x2: x, y2: hh }));
    for (let y = step; y < hh; y += step) svg.appendChild(s("line", { class: "grid", x1: 0, y1: y, x2: w, y2: y }));
  }

  function buildWorld(d) {
    const W = GEO.world;
    // « none » : l'écran a quasiment le ratio de la carte (2,47) ; les calques HTML se placent alors en % exacts.
    const svg = s("svg", { viewBox: `0 0 ${W.w} ${W.h}`, preserveAspectRatio: "none" });
    graticule(svg, W.w, W.h, 50);
    svg.appendChild(s("path", { class: "land", d: W.land }));
    svg.appendChild(s("path", { class: "fr", d: W.france }));
    const [px, py] = W.paris;
    const pct = (x, y) => [(x / W.w) * 100, (y / W.h) * 100];
    const fx = h("div", { class: "fx" });
    W.sources.forEach((src, i) => {
      const [x, y] = src.xy;
      // Arc courbé vers le nord (comme une trajectoire aérienne) entre la source et Paris.
      const mx = (x + px) / 2, my = (y + py) / 2 - Math.min(90, Math.abs(px - x) * 0.25 + 15);
      svg.appendChild(s("path", { class: "arc", d: `M${x},${y} Q${mx},${my} ${px},${py}` }));
      svg.appendChild(s("circle", { class: "origin", cx: x, cy: y, r: 2.2 }));
      // Points mobiles : animation de transform uniquement (pas de SMIL ni de filtre SVG, trop lents sur la box).
      const frames = [];
      for (let k = 0; k <= 16; k++) {
        const t = k / 16, u = 1 - t;
        const [qx, qy] = pct(u * u * x + 2 * u * t * mx + t * t * px, u * u * y + 2 * u * t * my + t * t * py);
        // Le conteneur mesure 1 % de l'écran : translate(N %) le déplace donc de N/100 % de l'écran.
        frames.push({ transform: `translate(${(qx * 100).toFixed(1)}%, ${(qy * 100).toFixed(1)}%)`,
                      opacity: k === 0 || k === 16 ? 0 : 1 });
      }
      const dur = (5 + (i * 1.7) % 6) * 1000;
      for (const offset of [0]) { // un seul point par trajectoire : 14 couches animées au lieu de 28
        const mover = h("div", { class: "mover" }, "<i></i>");
        fx.appendChild(mover);
        moverAnims.push([mover, frames, { duration: dur, delay: -(i * 900 + offset), iterations: Infinity }]);
      }
    });
    const [tx, ty] = pct(px, py);
    fx.appendChild(h("div", { class: "pin", style: `left:${tx}%;top:${ty}%` }, '<span class="ring"></span><span class="dot"></span>'));
    d.appendChild(svg);
    d.appendChild(fx);
    d.appendChild(h("div", { class: "label" }, 'MENACES ENTRANTES · <span class="warn">CIBLE : FRANCE</span>'));
  }

  function buildFrance(d) {
    const F = GEO.france;
    // La carte (carrée) occupe la moitié gauche ; la colonne de droite affiche le décompte des alertes.
    const svg = s("svg", { viewBox: `-40 0 ${F.w * 2.44} ${F.h}`, preserveAspectRatio: "none" });
    graticule(svg, F.w * 2.44, F.h, 40);
    const clip = s("clipPath", { id: "fr-clip" });
    clip.appendChild(s("rect", { x: -40, y: 0, width: F.w + 60, height: F.h }));
    svg.appendChild(clip);
    const g = s("g", { "clip-path": "url(#fr-clip)" });
    g.appendChild(s("path", { class: "neighbours", d: F.neighbours }));
    g.appendChild(s("path", { class: "country", d: F.france }));
    svg.appendChild(g);
    d.appendChild(svg);
    el.cityLayer = h("div", { class: "fx" });
    d.appendChild(el.cityLayer);
    el.frBox = { x0: -40, w: F.w * 2.44, h: F.h };
    const side = h("div", { class: "side" },
      '<div class="count">0<small> / 32</small></div><div class="caption">VILLES EN ALERTE</div><div class="feed"></div>');
    d.appendChild(side);
    d.appendChild(h("div", { class: "label" }, 'TERRITOIRE · <span class="warn">ALERTES ACTIVES</span>'));
    el.cityCount = side.querySelector(".count");
    el.feed = side.querySelector(".feed");
    el.cities = {};
    for (const c of F.cities) el.cities[c.name] = c.xy;
  }

  // ------------------------------------------------------------------ mises à jour
  function fmt(tz, t, opts) { return new Intl.DateTimeFormat("fr-FR", Object.assign({ timeZone: tz }, opts)).format(t); }

  function tick() {
    if (!state) return;
    const t = now();
    const date = new Date(t * 1000);

    // Caméras : horodatage façon enregistreur vidéo.
    const stamp = fmt("Europe/Paris", date, { day: "2-digit", month: "2-digit", year: "numeric" }) + " "
      + fmt("Europe/Paris", date, { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
    el.camTimes.forEach((b) => { b.textContent = stamp; });

    // Compte à rebours jusqu'à minuit.
    const remaining = Math.max(0, Math.floor(state.countdown_target - t));
    el.digits.textContent = `${pad(Math.floor(remaining / 3600))}:${pad(Math.floor(remaining / 60) % 60)}:${pad(remaining % 60)}`;
    el.countdown.classList.toggle("zero", remaining === 0);
    el.countdown.classList.toggle("urgent", remaining > 0 && remaining <= 600);
    const ramp = Math.max(60, state.crisis_ramp_minutes * 60);
    const progress = Math.min(1, Math.max(0, 1 - remaining / ramp));
    el.bar.style.transform = `scaleX(${progress.toFixed(4)})`;

    // Horloges du monde.
    for (const c of el.clocks) {
      c.time.textContent = fmt(c.tz, date, { hour: "2-digit", minute: "2-digit", second: "2-digit", hourCycle: "h23" });
      c.date.textContent = fmt(c.tz, date, { weekday: "long", day: "numeric", month: "long" }).toUpperCase();
    }

    // Carte de France : de plus en plus de villes en alerte à l'approche de minuit (2 au minimum).
    const total = CITY_ORDER.length;
    const wanted = remaining === 0 ? total : Math.max(2, Math.min(total, Math.round(2 + (total - 2) * Math.pow(progress, 0.85))));
    setCities(wanted, (k) => {
      // Heure à laquelle la k-ième ville passe en alerte (inverse de la formule ci-dessus).
      const p = k < 2 ? 0 : Math.pow((k - 1) / (total - 2), 1 / 0.85);
      return new Date((state.countdown_target - ramp * (1 - p)) * 1000);
    });
  }

  function setCities(n, alertDate) {
    if (n === shownCities) return;
    while (shownCities < n) {
      const name = CITY_ORDER[shownCities++];
      const [x, y] = el.cities[name];
      const b = el.frBox;
      const g = h("div", { class: "pin new" + (name === "Paris" ? " big" : ""), "data-city": name,
                           style: `left:${((x - b.x0) / b.w) * 100}%;top:${(y / b.h) * 100}%` },
                  '<span class="ring"></span><span class="dot"></span>');
      el.cityLayer.appendChild(g);
      setTimeout(() => g.classList.remove("new"), 6000);
      cityTimes[name] = fmt("Europe/Paris", alertDate(shownCities), { hour: "2-digit", minute: "2-digit", hourCycle: "h23" });
    }
    while (shownCities > n) {
      const name = CITY_ORDER[--shownCities];
      const g = el.cityLayer.querySelector(`[data-city="${name}"]`);
      if (g) g.remove();
    }
    el.cityCount.innerHTML = `${shownCities}<small> / ${CITY_ORDER.length}</small>`;
    el.feed.innerHTML = CITY_ORDER.slice(0, shownCities).reverse().slice(0, 6)
      .map((c) => `<div>⚠ ${cityTimes[c] || ""}  ${c.toUpperCase()}</div>`).join("");
  }

  // ------------------------------------------------------------------ bandeau défilant
  const TICKER_SPEED = 0.1; // fraction de la largeur de l'image parcourue par seconde (≈ 190 px/s en 1080p, rythme BFM)
  let tickerKey = null, tickerAnim = null;
  const esc = (t) => t.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));

  function renderTicker() {
    const msgs = state.ticker || [];
    const key = JSON.stringify(msgs);
    if (key === tickerKey) return;
    tickerKey = key;
    const html = msgs.map((m) => {
      const i = m.indexOf("  ");
      return i > 0 ? `<span class="msg"><b>${esc(m.slice(0, i))}</b>${esc(m.slice(i + 2))}</span>`
                   : `<span class="msg">${esc(m)}</span>`;
    }).join("");
    // Contenu doublé : on fait défiler d'une moitié exactement, la boucle est donc sans couture.
    el.tickerTrack.innerHTML = html + html;
    if (tickerAnim) { tickerAnim.cancel(); tickerAnim = null; }
    if (!msgs.length) return;
    requestAnimationFrame(() => {
      const half = el.tickerTrack.scrollWidth / 2;
      const speed = el.room.clientWidth * TICKER_SPEED;
      if (!half || !speed) { tickerKey = null; return; }
      tickerAnim = el.tickerTrack.animate([{ transform: "translateX(0)" }, { transform: `translateX(${-half}px)` }],
                                          { duration: (half / speed) * 1000, iterations: Infinity });
    });
  }

  let lastMissions = null;
  function renderMissions() {
    const ms = state.missions || [];
    let done = 0;
    el.missions.forEach((m, i) => {
      const ok = !!ms[i];
      if (ok) done++;
      const changed = lastMissions && ok && !lastMissions[i];
      m.classList.toggle("done", ok);
      m.querySelector(".icon").textContent = ok ? "✓" : String(i + 1);
      m.querySelector(".text").textContent = ok ? `Clé USB ${i + 1} récupérée` : `Clé USB ${i + 1} non récupérée`;
      m.querySelector(".state").textContent = ok ? "SÉCURISÉE" : "EN COURS";
      if (changed) { m.classList.remove("just"); void m.offsetWidth; m.classList.add("just"); }
    });
    el.missionCount.textContent = `${done} / 4`;
    lastMissions = ms.slice();
  }

  window.Crise = {
    show(st, nowFn) {
      if (!root) build();
      if (nowFn) now = nowFn;
      state = st;
      root.classList.remove("hidden");
      renderMissions();
      renderTicker();
      if (!movers.length) movers = moverAnims.map(([e, f, o]) => e.animate(f, o));
      tick();
      if (!timer) timer = setInterval(tick, 1000);
    },
    update(st) {
      state = st;
      if (root && !root.classList.contains("hidden")) { renderMissions(); renderTicker(); tick(); }
    },
    hide() {
      if (root) root.classList.add("hidden");
      if (tickerAnim) { tickerAnim.cancel(); tickerAnim = null; }
      tickerKey = null; // recalculé au prochain affichage (largeurs nulles tant que c'est masqué)
      movers.forEach((a) => a.cancel());
      movers = [];
      clearInterval(timer);
      timer = null;
    },
  };
})();
