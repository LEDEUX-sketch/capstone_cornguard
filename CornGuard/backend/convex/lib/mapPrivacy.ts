/**
 * Location/identity rules for the public map (mapReports). Pure functions with no Convex imports,
 * so they can be unit-tested (scripts/map-privacy.test.mts).
 *
 * The rule (agreed with the course instructor):
 * - Walked farms are public on the map (Dec 2026; replaces "a farm's location is private"): every
 *   signed-in farmer sees other farmers' walked outlines with the owner's profile name
 *   (`users.communityFarms`). Pin-only farms and the owner-only fields stay with the owner
 *   (`users.farmsForUser`), and a scan that hasn't been shared never leaves the phone.
 * - Sharing a disease report is the farmer's consent to show it where it is. A shared report
 *   appears on everyone's map at its exact location (the farm's pin when shared from a farm, else
 *   the phone's location at the scan), so nearby farmers can see how close it is. The app says so
 *   next to the Share button before the farmer taps it.
 * - A shared report also shows the reporter's profile name (instructor's requirement), and only
 *   that: never their email, phone or account id. The app says this next to the Share button too.
 *   Admins who need more (cluster investigation, dispute resolution) use `admin.mapReports`.
 *
 * This replaces the Nov 2026 rule that moved everyone else's reports to the barangay centroid and
 * hid the reporter: a centroid can't tell a farmer whether a report is next to their field.
 */

// No imports here by design (same reason as lib/outbreakRules.ts): callers pass any tables in, so
// this file stays a plain, dependency-free module the test file can import directly.

export type MapPoint = { lat: number; lng: number };
export type CentroidTable = Record<string, MapPoint>;

/** Exact point, raw lookup by "barangay||municipality" (same convention as barangayNeighbors.ts). */
export function centroidFor(centroids: CentroidTable, barangay: string, municipality: string): MapPoint | null {
  return centroids[`${barangay}||${municipality}`] ?? null;
}

/**
 * Where a shared report is shown on the public map: its exact location, for every viewer.
 * Returns null when the report has no usable coordinates, so callers leave it off the map.
 */
export function publicLocation(report: { latitude?: number; longitude?: number }): { latitude: number; longitude: number } | null {
  const { latitude, longitude } = report;
  if (latitude === undefined || longitude === undefined) return null;
  if (!Number.isFinite(latitude) || !Number.isFinite(longitude)) return null;
  // (0, 0) is "no fix" on some phones, not a real place in Bukidnon.
  if (latitude === 0 && longitude === 0) return null;
  return { latitude, longitude };
}

/**
 * The name shown on a shared report: the reporter's profile name, trimmed. Null when they have
 * none — never falls back to the email (unlike the admin pages), so contact details stay private.
 */
export function publicReporterName(user: { name?: string | null } | null): string | null {
  const name = user?.name?.trim();
  return name ? name : null;
}
