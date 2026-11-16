import fs from "node:fs";
import { geoEquirectangular, geoConicConformal, geoPath } from "d3-geo";
import { feature } from "topojson-client";
const out = process.argv[2];
const r = (n) => Math.round(n * 10) / 10;
const round = (d) => d.replace(/\d+\.\d+/g, (m) => String(r(+m)));

// ------------------------------------------------------------- carte du monde (TV7)
const w110 = JSON.parse(fs.readFileSync("node_modules/world-atlas/countries-110m.json"));
const countries = feature(w110, w110.objects.countries);
const WW = 1000, WH = 404;
const world = geoEquirectangular().scale(WW / (2 * Math.PI)).translate([WW / 2, WH / 2 + 50]); // décalé : peu d'Antarctique
const wp = geoPath(world);
const notAnt = countries.features.filter((f) => f.properties.name !== "Antarctica");
const worldLand = round(notAnt.filter((f) => f.id !== "250").map((f) => wp(f)).join(""));
const worldFrance = round(wp(countries.features.find((f) => f.id === "250")));
const P = (lon, lat) => world([lon, lat]).map(r);
const sources = {
  "New York": [-74, 40.7], "Pékin": [116.4, 39.9], "Moscou": [37.6, 55.8], "Rio": [-43.2, -22.9],
  "Sydney": [151.2, -33.9], "Le Cap": [18.4, -33.9], "Tokyo": [139.7, 35.7], "Los Angeles": [-118.2, 34],
  "Bombay": [72.8, 19], "Le Caire": [31.2, 30], "Buenos Aires": [-58.4, -34.6], "Reykjavik": [-21.9, 64.1],
  "Lagos": [3.4, 6.5], "Singapour": [103.8, 1.35],
};
const worldData = { w: WW, h: WH, land: worldLand, france: worldFrance, paris: P(2.35, 48.85),
  sources: Object.entries(sources).map(([n, [lo, la]]) => ({ name: n, xy: P(lo, la) })) };

// ------------------------------------------------------------- carte de France (TV8)
const w50 = JSON.parse(fs.readFileSync("node_modules/world-atlas/countries-50m.json"));
const c50 = feature(w50, w50.objects.countries);
const fr = c50.features.find((f) => f.id === "250");
// France métropolitaine (+ Corse) uniquement : on garde les polygones dans le cadre de l'Europe.
const metro = { type: "Feature", geometry: { type: "MultiPolygon",
  coordinates: fr.geometry.coordinates.filter((poly) => { const [lo, la] = poly[0][0]; return lo > -6 && lo < 10 && la > 41 && la < 52; }) } };
const FW = 430, FH = 430;
const proj = geoConicConformal().parallels([44, 49]).rotate([-3, 0]).fitExtent([[12, 12], [FW - 12, FH - 12]], metro);
const fp = geoPath(proj);
const neighbours = ["056", "276", "756", "380", "724", "442", "020", "826"].map((id) => c50.features.find((f) => f.id === id)).filter(Boolean);
const cities = [
  ["Paris", 2.35, 48.86], ["Marseille", 5.37, 43.3], ["Lyon", 4.84, 45.76], ["Toulouse", 1.44, 43.6],
  ["Nice", 7.26, 43.7], ["Nantes", -1.55, 47.22], ["Strasbourg", 7.75, 48.58], ["Montpellier", 3.88, 43.61],
  ["Bordeaux", -0.58, 44.84], ["Lille", 3.06, 50.63], ["Rennes", -1.68, 48.11], ["Reims", 4.03, 49.26],
  ["Le Havre", 0.11, 49.49], ["Toulon", 5.93, 43.12], ["Grenoble", 5.72, 45.19], ["Dijon", 5.04, 47.32],
  ["Brest", -4.49, 48.39], ["Clermont-Ferrand", 3.08, 45.78], ["Tours", 0.69, 47.39], ["Limoges", 1.26, 45.83],
  ["Metz", 6.18, 49.12], ["Perpignan", 2.9, 42.7], ["Orléans", 1.91, 47.9], ["Caen", -0.37, 49.18],
  ["Rouen", 1.1, 49.44], ["Nancy", 6.18, 48.69], ["Besançon", 6.02, 47.24], ["Poitiers", 0.34, 46.58],
  ["Pau", -0.37, 43.3], ["Ajaccio", 8.74, 41.92], ["La Rochelle", -1.15, 46.16], ["Avignon", 4.81, 43.95],
];
const franceData = { w: FW, h: FH, france: round(fp(metro)),
  neighbours: round(neighbours.map((f) => fp(f) || "").join("")),
  cities: cities.map(([n, lo, la]) => ({ name: n, xy: proj([lo, la]).map(r) })) };

fs.writeFileSync(out, "// Généré par le script de cartes (d3-geo + world-atlas, Natural Earth) — ne pas modifier à la main.\n"
  + "window.CRISE_GEO = " + JSON.stringify({ world: worldData, france: franceData }) + ";\n");
console.log("ok", fs.statSync(out).size, "octets");
