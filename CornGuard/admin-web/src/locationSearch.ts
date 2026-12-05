// Location search for the outbreak map. Bukidnon first, offline: every barangay plus every
// municipality in the bundled boundary file (bukidnon-barangays.json). Then any other place in the
// Philippines, online (OpenStreetMap via Photon, `searchOnline`). Only Bukidnon has outlines; an
// online result just flies there and drops a marker.
// KEEP IN SYNC with the inline copy in android/app/src/main/assets/map/outbreak-map.html.

export type LocationEntry = {
  kind: 'barangay' | 'municipality';
  /** Unset for a municipality. */
  barangay?: string;
  municipality: string;
  /** Main line shown in the results. */
  label: string;
  /** barangay||municipality, or ||municipality for a municipality (barangay names repeat across towns). */
  key: string;
  /** Normalised strings matched against the query. */
  name: string;
  /** name without "City of" / "(Capital)", so "malaybalay" ranks the city first. */
  shortName: string;
  full: string;
};

export const NO_LOCATION_MESSAGE = 'No places found.';
export const OFFLINE_MESSAGE = 'Offline — only Bukidnon places can be searched.';
export const SEARCHING_MESSAGE = 'Searching other places…';
export const ONLINE_HEADER = 'Other places (online)';

/** A place found online (outside the bundled boundaries). */
export type OnlinePlace = {
  kind: 'online';
  key: string;
  label: string;
  /** Town and province, for the right-hand column. */
  meta: string;
  lat: number;
  lng: number;
  /** [[south, west], [north, east]], when the place has an extent. */
  bounds?: [[number, number], [number, number]];
};

const PHOTON_URL = 'https://photon.komoot.io/api/';
/** Philippines, as minLon,minLat,maxLon,maxLat. */
const PH_BBOX = '116.9,4.5,126.7,21.3';
export const ONLINE_MIN_CHARS = 3;
export const ONLINE_DEBOUNCE_MS = 350;

/** Places in the Philippines matching `query` (Photon). Throws when offline or the service fails. */
export async function searchOnline(query: string, signal?: AbortSignal, limit = 8): Promise<OnlinePlace[]> {
  const url = `${PHOTON_URL}?q=${encodeURIComponent(query)}&limit=${limit * 2}&lang=en&bbox=${PH_BBOX}`;
  const res = await fetch(url, { signal });
  if (!res.ok) throw new Error(`search ${res.status}`);
  const body = await res.json();
  const seen = new Set<string>();
  const out: OnlinePlace[] = [];
  for (const f of body.features ?? []) {
    const p = f.properties ?? {};
    const c = f.geometry?.coordinates;
    if (p.countrycode !== 'PH' || !p.name || !Array.isArray(c)) continue;
    const meta = [p.city ?? p.county ?? p.district, p.state]
      .filter((x: string | undefined, i: number, a: (string | undefined)[]) => x && x !== p.name && a.indexOf(x) === i)
      .join(', ');
    const key = `online|${p.name}|${meta}`;
    if (seen.has(key)) continue;
    seen.add(key);
    const e = p.extent; // [minLon, maxLat, maxLon, minLat]
    out.push({
      kind: 'online',
      key,
      label: p.name,
      meta,
      lat: c[1],
      lng: c[0],
      bounds: Array.isArray(e) && e.length === 4 ? [[e[3], e[0]], [e[1], e[2]]] : undefined,
    });
  }
  return out.slice(0, limit);
}

/** Lowercase, accents stripped (Ñ → n), whitespace collapsed. */
export function normalizeName(s: string): string {
  return s
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim();
}

export function locationKey(barangay: string | undefined, municipality: string): string {
  return `${barangay ?? ''}||${municipality}`;
}

export function buildLocationIndex(
  features: { properties: { barangay: string; municipality: string } }[],
): LocationEntry[] {
  const index: LocationEntry[] = [];
  const seen = new Set<string>();
  const add = (barangay: string | undefined, municipality: string) => {
    const key = locationKey(barangay, municipality);
    if (seen.has(key)) return;
    seen.add(key);
    const name = barangay ?? municipality;
    index.push({
      kind: barangay ? 'barangay' : 'municipality',
      barangay,
      municipality,
      label: name,
      key,
      name: normalizeName(name),
      shortName: normalizeName(name.replace(/^city of /i, '').replace(/\(.*?\)/g, '')),
      full: normalizeName(barangay ? `${barangay} ${municipality}` : municipality),
    });
  };
  features.forEach((f) => {
    const { barangay, municipality } = f.properties;
    if (!municipality) return;
    add(undefined, municipality);
    if (barangay) add(barangay, municipality);
  });
  return index;
}

/** Lower is better; null = no match. */
function matchRank(entry: LocationEntry, q: string): number | null {
  const names = [entry.name, entry.shortName];
  if (names.some((n) => n === q)) return 0;
  if (names.some((n) => n.startsWith(q))) return 1;
  if (entry.name.split(' ').some((word) => word.startsWith(q))) return 2;
  if (entry.name.includes(q)) return 3;
  // e.g. "poblacion valencia", or just the town name for its barangays
  if (q.split(' ').every((word) => entry.full.includes(word))) return 4;
  return null;
}

export function searchLocations(index: LocationEntry[], query: string, limit = 12): LocationEntry[] {
  const q = normalizeName(query);
  if (!q) return [];
  return index
    .map((entry) => ({ entry, rank: matchRank(entry, q) }))
    .filter((m): m is { entry: LocationEntry; rank: number } => m.rank !== null)
    .sort(
      (a, b) =>
        a.rank - b.rank ||
        (a.entry.kind === b.entry.kind ? 0 : a.entry.kind === 'municipality' ? -1 : 1) ||
        a.entry.label.localeCompare(b.entry.label) ||
        a.entry.municipality.localeCompare(b.entry.municipality),
    )
    .slice(0, limit)
    .map((m) => m.entry);
}
