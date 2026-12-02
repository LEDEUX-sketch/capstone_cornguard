// Seeds farm-based Common Rust baselines on a DEV deployment, for the outbreak map's Baselines panel.
//
//   node scripts/seed-farm-baselines.mjs          seed the four barangays below
//   node scripts/seed-farm-baselines.mjs --clear  remove their seed farmers, farms and scans again
//
// Per barangay: 5 seed farmers managing 10 farms (2, 3, 3, 1, 1), one verified Common Rust scan per
// farm, spread over the 4 weeks before the current 7 days as 3, 3, 2, 2 farms a week (each farmer's
// farms in different weeks). That clears the warm-up (4 weeks, 10 scans) and gives a baseline of
// 2.5 farms a week: Moderate at 5 farms, Severe at 8. Each barangay gets its own farmers and scans.
// Farm pins are spread inside the barangay's outline in the app's bundled boundary file.

import { execSync } from "node:child_process";
import { readFileSync } from "node:fs";

const clear = process.argv.includes("--clear");
const DISEASE = "common_rust";
const MUNICIPALITY = "Manolo Fortich";
const BARANGAYS = ["Santo Niño", "Dalirig", "Damilag", "Diclum"];
const FARMS_PER_FARMER = [2, 3, 3, 1, 1];
// Week (1 = the week just before the current 7 days) of each farm, farmer by farmer: weeks 1-4 get
// 3, 3, 2, 2 farms. Scans sit mid-week: 10.5, 17.5, 24.5, 31.5 days ago.
const WEEK_OF = { 1: [1, 2], 2: [1, 2, 3], 3: [1, 2, 3], 4: [4], 5: [4] };
const DAYS_AGO = { 1: 10.5, 2: 17.5, 3: 24.5, 4: 31.5 };

const geo = JSON.parse(readFileSync(
  new URL("../../android/app/src/main/assets/geo/bukidnon-barangays.json", import.meta.url), "utf8"));

const inRing = (ring, x, y) => {
  let inside = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const [xi, yi] = ring[i], [xj, yj] = ring[j];
    if ((yi > y) !== (yj > y) && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) inside = !inside;
  }
  return inside;
};
const polygonsOf = (f) => (f.geometry.type === "Polygon" ? [f.geometry.coordinates] : f.geometry.coordinates);
const inside = (polys, x, y) => polys.some((p) => inRing(p[0], x, y) && !p.slice(1).some((h) => inRing(h, x, y)));

/** [n] points inside the barangay, spread over its area (a grid, then every k-th inside point). */
function pinsIn(barangay, n) {
  const f = geo.features.find((x) => x.properties.barangay === barangay && x.properties.municipality === MUNICIPALITY);
  if (!f) throw new Error(`"${barangay}, ${MUNICIPALITY}" is not in the boundary file.`);
  const polys = polygonsOf(f);
  const xs = polys.flatMap((p) => p[0].map((c) => c[0]));
  const ys = polys.flatMap((p) => p[0].map((c) => c[1]));
  const [minX, maxX, minY, maxY] = [Math.min(...xs), Math.max(...xs), Math.min(...ys), Math.max(...ys)];
  const pts = [];
  const G = 40;
  for (let i = 1; i < G; i++) {
    for (let j = 1; j < G; j++) {
      const x = minX + ((maxX - minX) * i) / G, y = minY + ((maxY - minY) * j) / G;
      if (inside(polys, x, y)) pts.push([y, x]);
    }
  }
  if (pts.length < n) throw new Error(`Only ${pts.length} grid points inside ${barangay}.`);
  const step = pts.length / n;
  return Array.from({ length: n }, (_, k) => pts[Math.floor(k * step + step / 2)]).map(([lat, lng]) => ({
    latitude: Math.round(lat * 1e6) / 1e6, longitude: Math.round(lng * 1e6) / 1e6,
  }));
}

// npx convex run on Windows mangles non-ASCII arguments: send them as JSON \u escapes.
const asciiJson = (o) => JSON.stringify(o).replace(/[\u0080-￿]/g, (c) => `\\u${c.charCodeAt(0).toString(16).padStart(4, "0")}`);
const run = (args) => {
  // Only the quotes are escaped for the shell: a doubled backslash would turn ñ into literal text.
  const out = execSync(`npx convex run devAccounts:seedFarmBaseline "${asciiJson(args).replace(/"/g, '\\"')}"`,
    { encoding: "utf8", env: process.env }).trim();
  console.log(out.split("\n").pop());
};

for (const barangay of BARANGAYS) {
  if (clear) {
    run({ barangay, municipality: MUNICIPALITY, diseaseCode: DISEASE, clear: true });
    continue;
  }
  const pins = pinsIn(barangay, FARMS_PER_FARMER.reduce((a, b) => a + b, 0));
  const farms = [];
  FARMS_PER_FARMER.forEach((count, i) => {
    const farmer = i + 1;
    for (let k = 0; k < count; k++) {
      const pin = pins[farms.length];
      farms.push({ farmer, name: `Farm ${String.fromCharCode(65 + k)}`, ...pin, daysAgo: DAYS_AGO[WEEK_OF[farmer][k]] });
    }
  });
  run({ barangay, municipality: MUNICIPALITY, diseaseCode: DISEASE, farms });
}
