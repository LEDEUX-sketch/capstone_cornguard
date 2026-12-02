// Unit tests for the outbreak level rules (convex/lib/outbreakRules.ts). Run: npm run test:rules
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  OUTBREAK_RULES, WEEK_MS, classifyOutbreak, farmUnit, farmsNeeded, heatIntensity, isDataPoorCluster, mayBorrowBaseline,
  monitoringStatus, neighbourhoodWeeks, weeklyBaseline, weightOf,
} from "../convex/lib/outbreakRules.ts";

const NOW = 1_800_000_000_000;

test("borrowing: only 4 weeks after the barangay's first disease report", () => {
  assert.equal(mayBorrowBaseline(null, NOW), false);                    // no disease report yet: never
  assert.equal(mayBorrowBaseline(NOW - 3.9 * WEEK_MS, NOW), false);     // still collecting its own data
  assert.equal(mayBorrowBaseline(NOW - 4 * WEEK_MS, NOW), true);
  assert.equal(mayBorrowBaseline(NOW - 10 * WEEK_MS, NOW), true);
});

test("confidence weights", () => {
  assert.equal(weightOf(0.93), 1.0);
  assert.equal(weightOf(0.8), 1.0);
  assert.equal(weightOf(0.7), 0.6);
  assert.equal(weightOf(0.6), 0.6);
  assert.equal(weightOf(0.5), 0.3);
});

test("warm-up: collecting until 4 weeks since the first scan AND 10 scans", () => {
  const status = (weeks: number, scans: number, dataWeeks = 4) =>
    monitoringStatus({ firstScanAt: NOW - weeks * WEEK_MS, historyScans: scans, dataWeeks, now: NOW });
  assert.equal(monitoringStatus({ firstScanAt: null, historyScans: 0, dataWeeks: 0, now: NOW }), "collecting");
  assert.equal(status(3.9, 50), "collecting");   // not 4 weeks yet
  assert.equal(status(8, 9), "collecting");      // too few scans
  assert.equal(status(4, 10), "provisional");
  assert.equal(status(20, 40, 11), "provisional");
  assert.equal(status(20, 40, 12), "established");
});

test("baseline skips weeks with no data at all, but counts real zeros", () => {
  assert.deepEqual(weeklyBaseline([]), { baseline: 0, dataWeeks: 0, excludedWeeks: 0 });
  assert.deepEqual(weeklyBaseline([
    { hasData: true, farms: 2 }, { hasData: false, farms: 0 }, { hasData: true, farms: 0 }, { hasData: true, farms: 1 },
  ]), { baseline: 1, dataWeeks: 3, excludedWeeks: 0 });
});

const weeksOf = (...farms: number[]) => farms.map((f) => ({ hasData: true, farms: f }));

test("outbreak weeks are left out of the baseline (Serfling / Farrington)", () => {
  // 9 normal weeks at 3 farms + 3 outbreak weeks at 12: plain average 5.25 -> Moderate cut-off 11.
  const r = weeklyBaseline(weeksOf(3, 3, 3, 3, 3, 3, 3, 3, 3, 12, 12, 12));
  assert.deepEqual(r, { baseline: 3, dataWeeks: 12, excludedWeeks: 3 });
  assert.equal(farmsNeeded(r.baseline, 3, 5), 9); // Severe at 9, not 16
});

test("a single spike in a quiet area is left out (3-farm floor)", () => {
  // Average 0.6 -> cut-off max(3, 2) = 3: the 3-farm week is an outbreak week.
  assert.deepEqual(weeklyBaseline(weeksOf(0, 0, 0, 0, 3)), { baseline: 0, dataWeeks: 5, excludedWeeks: 1 });
});

test("steady weeks: nothing is left out", () => {
  assert.deepEqual(weeklyBaseline(weeksOf(2, 3, 2, 3, 2, 3)), { baseline: 2.5, dataWeeks: 6, excludedWeeks: 0 });
  // Just under the cut-off (average 2.5 -> 5): a 4-farm week stays in.
  assert.equal(weeklyBaseline(weeksOf(2, 2, 2, 4)).excludedWeeks, 0);
});

test("guard: if every week were flagged, the plain average is used", () => {
  const rules = { ...OUTBREAK_RULES, moderateRatio: 0, minModerateFarms: 0 };
  assert.deepEqual(weeklyBaseline(weeksOf(1, 2, 3), rules), { baseline: 2, dataWeeks: 3, excludedWeeks: 0 });
});

test("cut-offs: 2x / 3x the baseline, never below 3 / 5 farms", () => {
  // baseline farms per week -> [moderate at, severe at]
  const table: [number, number, number][] = [
    [0, 3, 5], [0.5, 3, 5], [1, 3, 5], [1.5, 3, 5], [2, 4, 6], [2.5, 5, 8], [3, 6, 9], [5, 10, 15],
  ];
  for (const [baseline, moderate, severe] of table) {
    assert.equal(farmsNeeded(baseline, 2, 3), moderate, `moderate @ ${baseline}`);
    assert.equal(farmsNeeded(baseline, 3, 5), severe, `severe @ ${baseline}`);
  }
});

test("while collecting, any number of reports stays Mild (Undetermined)", () => {
  assert.equal(classifyOutbreak({ farms: 20, score: 20, baseline: 0, status: "collecting" }).tier, "mild");
});

test("zero baseline: the farm minimums decide", () => {
  const level = (farms: number, score = farms) => classifyOutbreak({ farms, score, baseline: 0, status: "provisional" }).tier;
  assert.equal(level(2), "mild");
  assert.equal(level(3), "moderate");
  assert.equal(level(4), "moderate");
  assert.equal(level(5), "severe");
});

test("a disease that is normally present needs more farms", () => {
  const r = classifyOutbreak({ farms: 5, score: 5, baseline: 2, status: "established" });
  assert.deepEqual(r, { tier: "moderate", moderateAt: 4, severeAt: 6 });
  assert.equal(classifyOutbreak({ farms: 3, score: 3, baseline: 2, status: "established" }).tier, "mild");
  assert.equal(classifyOutbreak({ farms: 6, score: 6, baseline: 2, status: "established" }).tier, "severe");
});

test("weak evidence: farms are enough but the score is not", () => {
  assert.equal(classifyOutbreak({ farms: 3, score: 1.8, baseline: 0, status: "provisional" }).tier, "mild");
  assert.equal(classifyOutbreak({ farms: 5, score: 3.5, baseline: 0, status: "provisional" }).tier, "moderate");
});

test("borrowed baseline: averaged over the neighbours that scan; silent ones don't dilute", () => {
  const own = [{ hasData: false, farms: 0 }, { hasData: false, farms: 0 }];
  const a = [{ hasData: true, farms: 4 }, { hasData: true, farms: 2 }];
  const b = [{ hasData: true, farms: 2 }, { hasData: false, farms: 0 }];
  const silent = [{ hasData: false, farms: 0 }, { hasData: false, farms: 0 }];
  const { activeAreas, weeks } = neighbourhoodWeeks([own, a, b, silent]);
  assert.equal(activeAreas, 2);
  assert.deepEqual(weeks, [{ hasData: true, farms: 3 }, { hasData: true, farms: 1 }]);
  assert.equal(weeklyBaseline(weeks).baseline, 2);
  assert.deepEqual(neighbourhoodWeeks([own, silent]), {
    activeAreas: 0, weeks: [{ hasData: false, farms: 0 }, { hasData: false, farms: 0 }],
  });
});

test("data-poor cluster: Severe's minimums, only while collecting", () => {
  assert.equal(isDataPoorCluster({ farms: 5, score: 4, status: "collecting" }), true);
  assert.equal(isDataPoorCluster({ farms: 4, score: 5, status: "collecting" }), false);
  assert.equal(isDataPoorCluster({ farms: 5, score: 3.5, status: "collecting" }), false);
  assert.equal(isDataPoorCluster({ farms: 9, score: 9, status: "provisional" }), false);
});

test("map heat: fixed scale, bands match the alert levels", () => {
  const heat = (tier: "mild" | "moderate" | "severe", farms: number, status: "collecting" | "provisional" = "provisional") =>
    heatIntensity({ tier, status, farms, moderateAt: 3, severeAt: 5 });
  // Collecting data: no heat at all (hatched on the map), whatever the counts.
  assert.equal(heat("mild", 9, "collecting"), null);
  assert.equal(heat("mild", 0), 0);
  // Mild never reaches the Moderate band.
  assert.ok(heat("mild", 1)! > 0 && heat("mild", 1)! < 0.45);
  assert.equal(heat("mild", 50), 0.45);
  // Thresholds map exactly to 0.5 (Moderate, 2x) and 0.8 (Severe, 3x).
  assert.equal(heat("moderate", 3), 0.5);
  assert.ok(heat("moderate", 4)! > 0.5 && heat("moderate", 4)! < 0.8);
  assert.equal(heat("severe", 5), 0.8);
  assert.equal(heat("severe", 10), 1);
  assert.equal(heat("severe", 99), 1);
  // Monotonic within each band.
  assert.ok(heat("mild", 2)! > heat("mild", 1)!);
  assert.ok(heat("severe", 7)! > heat("severe", 6)!);
  // Missing thresholds (rows from before baselines) fall back to the minimum farm counts.
  assert.equal(heatIntensity({ tier: "moderate", status: "provisional", farms: 3, moderateAt: null, severeAt: null }), 0.5);
});

test("farmUnit: the scan's farm, else its account", () => {
  assert.equal(farmUnit({ userId: "u1", farmId: "f1" }), "farm:f1");
  assert.equal(farmUnit({ userId: "u1", farmId: null }), "user:u1");
  assert.equal(farmUnit({ userId: "u1" }), "user:u1");
  // One farmer with three farms = three units; the same farm twice = one.
  const units = new Set([
    { userId: "u1", farmId: "a" }, { userId: "u1", farmId: "b" }, { userId: "u1", farmId: "c" }, { userId: "u1", farmId: "a" },
  ].map(farmUnit));
  assert.equal(units.size, 3);
});

test("baseline example: 10 farms over 4 weeks (3, 3, 2, 2) = 2.5 a week; Moderate 5, Severe 8", () => {
  const b = weeklyBaseline([3, 3, 2, 2].map((farms) => ({ hasData: true, farms })));
  assert.equal(b.baseline, 2.5);
  assert.equal(b.excludedWeeks, 0);
  assert.equal(farmsNeeded(b.baseline, OUTBREAK_RULES.moderateRatio, OUTBREAK_RULES.minModerateFarms), 5);
  assert.equal(farmsNeeded(b.baseline, OUTBREAK_RULES.severeRatio, OUTBREAK_RULES.minSevereFarms), 8);
});

test("farmers: one farmer can't raise a level, however many farms", () => {
  const level = (farms: number, farmers: number) =>
    classifyOutbreak({ farms, farmers, score: farms, baseline: 2.5, status: "provisional" }).tier;
  assert.equal(level(10, 1), "mild"); // one farmer, 10 farms
  assert.equal(level(5, 2), "moderate"); // 2 farmers, 5 farms: Moderate (5) but not Severe (needs 3 farmers)
  assert.equal(level(8, 2), "moderate");
  assert.equal(level(8, 3), "severe");
  assert.equal(level(4, 4), "mild"); // enough farmers, too few farms (Moderate at 5)
});

test("data-poor cluster needs 3 different farmers", () => {
  assert.equal(isDataPoorCluster({ farms: 6, farmers: 2, score: 6, status: "collecting" }), false);
  assert.equal(isDataPoorCluster({ farms: 6, farmers: 3, score: 6, status: "collecting" }), true);
});
