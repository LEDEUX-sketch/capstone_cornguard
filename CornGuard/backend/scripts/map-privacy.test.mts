// Unit tests for the public-map location rules (convex/lib/mapPrivacy.ts). Run: npm run test:rules
import assert from "node:assert/strict";
import { test } from "node:test";
import { centroidFor, publicLocation, publicReporterName } from "../convex/lib/mapPrivacy.ts";
import { BARANGAY_CENTROIDS } from "../convex/lib/barangayCentroids.ts";

// A barangay known to exist in the bundled boundaries (asserted, not assumed, so this test fails
// loudly if the generated data file is ever empty or the key convention changes).
const [KNOWN_KEY, KNOWN_POINT] = Object.entries(BARANGAY_CENTROIDS)[0];
const [KNOWN_BARANGAY, KNOWN_MUNICIPALITY] = KNOWN_KEY.split("||");

test("centroidFor: known barangay returns its generated centroid", () => {
  assert.deepEqual(centroidFor(BARANGAY_CENTROIDS, KNOWN_BARANGAY, KNOWN_MUNICIPALITY), KNOWN_POINT);
});

test("centroidFor: unknown barangay returns null, not a guess", () => {
  assert.equal(centroidFor(BARANGAY_CENTROIDS, "Nowhere At All", "Nonexistent Town"), null);
});

test("publicLocation: a shared report is shown at its exact location, not moved to a centroid", () => {
  assert.deepEqual(publicLocation({ latitude: 8.123456, longitude: 125.123456 }), { latitude: 8.123456, longitude: 125.123456 });
});

test("publicLocation: a report without coordinates is left off the map", () => {
  assert.equal(publicLocation({}), null);
  assert.equal(publicLocation({ latitude: 8.1 }), null);
  assert.equal(publicLocation({ longitude: 125.1 }), null);
});

test("publicLocation: (0, 0) and non-numbers are 'no fix', not a place", () => {
  assert.equal(publicLocation({ latitude: 0, longitude: 0 }), null);
  assert.equal(publicLocation({ latitude: Number.NaN, longitude: 125.1 }), null);
  assert.equal(publicLocation({ latitude: 8.1, longitude: Number.POSITIVE_INFINITY }), null);
});

test("publicLocation: returns only the coordinates, never other report fields (no identity)", () => {
  const report = { latitude: 8.2, longitude: 125.2, userId: "user_1", reporterName: "Juan" } as {
    latitude: number; longitude: number;
  };
  assert.deepEqual(Object.keys(publicLocation(report)!).sort(), ["latitude", "longitude"]);
});

test("publicReporterName: shows the profile name, trimmed", () => {
  assert.equal(publicReporterName({ name: "  Juan Dela Cruz " }), "Juan Dela Cruz");
});

test("publicReporterName: no name means null, never the email or another contact detail", () => {
  const user = { name: "", email: "juan@example.com", phone: "09171234567" } as { name?: string };
  assert.equal(publicReporterName(user), null);
  assert.equal(publicReporterName({ name: "   " }), null);
  assert.equal(publicReporterName({}), null);
  assert.equal(publicReporterName(null), null);
});

test("every generated centroid is a plausible Bukidnon-area lat/lng (sanity bound, not survey-grade)", () => {
  for (const [key, point] of Object.entries(BARANGAY_CENTROIDS)) {
    assert.ok(point.lat > 6 && point.lat < 10, `${key} latitude ${point.lat} looks out of range`);
    assert.ok(point.lng > 123 && point.lng < 126, `${key} longitude ${point.lng} looks out of range`);
  }
});
