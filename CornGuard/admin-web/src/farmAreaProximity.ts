// D-13 demo farm areas: farm level and impact zones. Pure functions (no Leaflet, no React), tested by
// farmAreaProximity.test.mts (`npm test`). The impact zone is a distance check, not a prediction.
// KEEP IN SYNC with the copy in android/app/src/main/assets/map/outbreak-map.html.

/** Impact-zone radii offered on the maps (metres). No hazard-specific default (D-07, D-13). */
export const IMPACT_RADII_M = [500, 1000, 2000, 5000] as const;
export type ImpactRadius = (typeof IMPACT_RADII_M)[number];

/** A shown level on a farm: the outbreak tiers, plus 'review' (an admin hasn't confirmed it yet). */
export type FarmLevel = 'severe' | 'moderate' | 'review' | 'mild';

/** Which level wins when a farm has several diseases (higher first). */
const LEVEL_RANK: Record<FarmLevel, number> = { severe: 4, moderate: 3, review: 2, mild: 1 };

export type DemoReport = {
  diseaseCode: string;
  count: number;
  confidence: number;
  daysAgo: number;
  verifiedBy: 'auto' | 'admin';
  /** Used when the barangay has no real level for the disease; 'past' = shared 2-4 weeks ago. */
  sampleLevel: FarmLevel | 'past';
};

export type DemoFarmArea = {
  areaId: string;
  barangay: string;
  municipality: string;
  areaHa: number;
  cropPct: number;
  centerLat: number;
  centerLng: number;
  /** GeoJSON Polygon coordinates: rings of [lng, lat]. */
  coordinates: number[][][];
  reports: DemoReport[];
  /**
   * Set for a real farm a farmer walked with GPS in the app (admin.walkedFarms), shown through the
   * same layer and card as the demo areas. Its reports are its own verified shares; with no real
   * barangay level, a disease shared in the last 7 days shows as Mild.
   */
  walked?: { name: string; ownerName: string; pointCount: number; recordedAt: number | null };
};

export type LatLng = { lat: number; lng: number };

export const areaKey = (barangay: string, municipality: string) => `${barangay}||${municipality}`;

/**
 * Real shown level for a barangay + disease (from getAllStats: 'review' while pending validation),
 * or undefined when the barangay has none. Keyed `${barangay}||${municipality}||${diseaseCode}`.
 */
export type RealLevels = ReadonlyMap<string, string>;

export type FarmDisease = DemoReport & {
  /** Level shown on the farm for this disease; null for a report from 2-4 weeks ago. */
  level: FarmLevel | null;
  /** 'barangay' = the barangay's real outbreak level (D-13 option A); 'sample' = demo data. */
  levelSource: 'barangay' | 'sample' | null;
};

/**
 * A farm's diseases with their levels (D-13 option A): each disease shared from the farm in the last
 * 7 days takes its barangay's real outbreak level; with none yet, the sample level from the demo data.
 * Sorted highest level first; past reports last.
 */
export function farmDiseases(area: Pick<DemoFarmArea, 'barangay' | 'municipality' | 'reports'>, real: RealLevels): FarmDisease[] {
  const out = area.reports.map((r): FarmDisease => {
    if (r.sampleLevel === 'past') return { ...r, level: null, levelSource: null };
    const realLevel = real.get(`${areaKey(area.barangay, area.municipality)}||${r.diseaseCode}`);
    if (realLevel && realLevel in LEVEL_RANK) return { ...r, level: realLevel as FarmLevel, levelSource: 'barangay' };
    return { ...r, level: r.sampleLevel, levelSource: 'sample' };
  });
  return out.sort((a, b) => (b.level ? LEVEL_RANK[b.level] : 0) - (a.level ? LEVEL_RANK[a.level] : 0));
}

/** The farm's colour: its highest current level among the diseases passing `include`, or null. */
export function farmLevel(diseases: FarmDisease[], include: (d: FarmDisease) => boolean = () => true): FarmLevel | null {
  let best: FarmLevel | null = null;
  for (const d of diseases) {
    if (!d.level || !include(d)) continue;
    if (!best || LEVEL_RANK[d.level] > LEVEL_RANK[best]) best = d.level;
  }
  return best;
}

const EARTH_RADIUS_M = 6_371_008.8;
const rad = (deg: number) => (deg * Math.PI) / 180;

/** Great-circle distance in metres. */
export function haversineM(a: LatLng, b: LatLng): number {
  const dLat = rad(b.lat - a.lat);
  const dLng = rad(b.lng - a.lng);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLng / 2) ** 2;
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Point-in-ring test (ray casting) on [lng, lat] pairs. */
function inRing(x: number, y: number, ring: number[][]): boolean {
  let inside = false;
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const [xi, yi] = ring[i];
    const [xj, yj] = ring[j];
    if ((yi > y) !== (yj > y) && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) inside = !inside;
  }
  return inside;
}

/**
 * Shortest distance in metres from a point to a polygon (0 when inside). Uses a flat projection
 * centred on the point, accurate to well under 1% at the impact-zone distances (≤ 5 km).
 */
export function distanceToPolygonM(p: LatLng, coordinates: number[][][]): number {
  const [outer, ...holes] = coordinates;
  if (!outer || outer.length === 0) return Infinity;
  if (inRing(p.lng, p.lat, outer) && !holes.some((h) => inRing(p.lng, p.lat, h))) return 0;
  const mx = rad(1) * EARTH_RADIUS_M * Math.cos(rad(p.lat)); // metres per degree of longitude here
  const my = rad(1) * EARTH_RADIUS_M;
  let best = Infinity;
  for (const ring of coordinates) {
    for (let i = 0; i + 1 < ring.length; i++) {
      const ax = (ring[i][0] - p.lng) * mx, ay = (ring[i][1] - p.lat) * my;
      const bx = (ring[i + 1][0] - p.lng) * mx, by = (ring[i + 1][1] - p.lat) * my;
      const dx = bx - ax, dy = by - ay;
      const len2 = dx * dx + dy * dy;
      const t = len2 === 0 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
      best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
    }
  }
  return best;
}

export type ImpactZoneOrigin = { kind: 'farm_area'; id: string; point: LatLng } | { kind: 'own_farm_pin'; point: LatLng };

export type ImpactZoneSummary = {
  origin: ImpactZoneOrigin;
  radiusM: number;
  /** Demo areas with any part within the radius (the origin area excluded), nearest first. */
  farms: { area: DemoFarmArea; distanceM: number; level: FarmLevel | null }[];
  /** Barangays those farms are in (any municipality), most affected farms first. */
  barangays: {
    barangay: string;
    municipality: string;
    farmAreaCount: number;
    farmsWithDisease: number;
    /** The barangay's own highest shown outbreak level (real, from getAllStats), if any. */
    level: FarmLevel | null;
  }[];
  /** Real verified reports (last 28 days, as the map receives them) inside the circle. */
  verifiedReportsInZone: number;
};

/**
 * Farms within `radiusM` of the origin, grouped by barangay across barangay and municipal lines
 * (contract: ImpactZoneSummary in 08_DATA_AND_INTEGRATION_CONTRACT.md).
 */
export function impactZone(opts: {
  origin: ImpactZoneOrigin;
  radiusM: number;
  areas: readonly DemoFarmArea[];
  real: RealLevels;
  /** Real reports from mapReports; only those inside the circle are counted. */
  reports?: readonly { latitude: number; longitude: number }[];
  /** Optional filter on which diseases count (the map's disease/level filters). */
  include?: (d: FarmDisease) => boolean;
}): ImpactZoneSummary {
  const { origin, radiusM, areas, real, reports = [], include } = opts;
  const p = origin.point;
  // Cheap bounding-box reject before the exact distance (areas are under 300 m across).
  const padLat = (radiusM + 1000) / 111_000;
  const padLng = padLat / Math.max(0.1, Math.cos(rad(p.lat)));
  const farms: ImpactZoneSummary['farms'] = [];
  for (const area of areas) {
    if (origin.kind === 'farm_area' && area.areaId === origin.id) continue;
    if (Math.abs(area.centerLat - p.lat) > padLat || Math.abs(area.centerLng - p.lng) > padLng) continue;
    const distanceM = distanceToPolygonM(p, area.coordinates);
    if (distanceM > radiusM) continue;
    farms.push({ area, distanceM, level: farmLevel(farmDiseases(area, real), include) });
  }
  farms.sort((a, b) => a.distanceM - b.distanceM || a.area.areaId.localeCompare(b.area.areaId));

  const byBarangay = new Map<string, ImpactZoneSummary['barangays'][number]>();
  for (const f of farms) {
    const key = areaKey(f.area.barangay, f.area.municipality);
    let row = byBarangay.get(key);
    if (!row) {
      row = { barangay: f.area.barangay, municipality: f.area.municipality, farmAreaCount: 0, farmsWithDisease: 0, level: barangayLevel(key, real) };
      byBarangay.set(key, row);
    }
    row.farmAreaCount++;
    if (f.level) row.farmsWithDisease++;
  }
  const barangays = [...byBarangay.values()].sort((a, b) =>
    b.farmsWithDisease - a.farmsWithDisease || b.farmAreaCount - a.farmAreaCount || a.barangay.localeCompare(b.barangay));

  const verifiedReportsInZone = reports.filter((r) => haversineM(p, { lat: r.latitude, lng: r.longitude }) <= radiusM).length;
  return { origin, radiusM, farms, barangays, verifiedReportsInZone };
}

/** Highest real shown level of any disease in a barangay (`key` = barangay||municipality). */
function barangayLevel(key: string, real: RealLevels): FarmLevel | null {
  let best: FarmLevel | null = null;
  const prefix = `${key}||`;
  real.forEach((tier, k) => {
    if (!k.startsWith(prefix) || !(tier in LEVEL_RANK)) return;
    const t = tier as FarmLevel;
    if (!best || LEVEL_RANK[t] > LEVEL_RANK[best]) best = t;
  });
  return best;
}
