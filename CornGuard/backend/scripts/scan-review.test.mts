// Unit tests for the auto-verify / review rule (convex/lib/scanReview.ts). Run: npm run test:rules
import assert from "node:assert/strict";
import { test } from "node:test";
import { AUTO_VERIFY_CONFIDENCE, AUTO_VERIFY_MAX_AGE_MS, autoVerifies, reviewReasons } from "../convex/lib/scanReview.ts";

const NOW = Date.UTC(2026, 11, 4, 8);
const DAY = 24 * 60 * 60 * 1000;
const scan = (over: Partial<Parameters<typeof reviewReasons>[0]> = {}) =>
  ({ confidence: 0.9, hasPhoto: true, capturedAt: NOW - DAY, sharedAt: NOW, ...over });

test("cut-off is 80% (SCAN_REVIEW_THRESHOLD.md; KEEP IN SYNC with ConfidenceBand.AUTO_VERIFY_AT)", () => {
  assert.equal(AUTO_VERIFY_CONFIDENCE, 0.8);
  assert.equal(AUTO_VERIFY_MAX_AGE_MS, 14 * DAY);
});

test("a confident, recent scan with a photo is verified automatically", () => {
  assert.deepEqual(reviewReasons(scan()), []);
  assert.equal(autoVerifies(scan({ confidence: 0.8 })), true);
});

test("below 80% waits for an admin as low confidence", () => {
  assert.deepEqual(reviewReasons(scan({ confidence: 0.7999 })), ["low_confidence"]);
  assert.deepEqual(reviewReasons(scan({ confidence: 0.6 })), ["low_confidence"]);
  assert.equal(autoVerifies(scan({ confidence: 0.79 })), false);
});

test("no photo waits even when confident", () => {
  assert.deepEqual(reviewReasons(scan({ hasPhoto: false })), ["no_photo"]);
});

test("a scan captured more than 14 days before sharing is old", () => {
  assert.deepEqual(reviewReasons(scan({ capturedAt: NOW - 15 * DAY })), ["old_scan"]);
  assert.deepEqual(reviewReasons(scan({ capturedAt: NOW - 14 * DAY })), [], "exactly 14 days is still recent");
});

test("several reasons are all reported", () => {
  assert.deepEqual(reviewReasons(scan({ confidence: 0.72, hasPhoto: false })), ["low_confidence", "no_photo"]);
  assert.deepEqual(reviewReasons(scan({ confidence: 0.5, hasPhoto: false, capturedAt: NOW - 30 * DAY })),
    ["low_confidence", "no_photo", "old_scan"]);
});

test("a missing or invalid confidence never auto-verifies", () => {
  assert.deepEqual(reviewReasons(scan({ confidence: Number.NaN })), ["low_confidence"]);
});
