// Unit tests for admin validation of outbreaks (convex/lib/outbreakValidation.ts). Run: npm run test:rules
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  CONFIRMATION_MS, REJECTION_HOLD_MS, confirmedLevel, displayTier, heldByRejection, nextPendingAction, validationState,
  type OutbreakDecision,
} from "../convex/lib/outbreakValidation.ts";

const NOW = 1_800_000_000_000;
const DAY = 24 * 60 * 60 * 1000;
const row = (o: Partial<OutbreakDecision>): OutbreakDecision => ({ id: "x", status: "pending", level: "moderate", ...o });

test("the map never shows more than an admin confirmed", () => {
  assert.equal(displayTier("severe", null), "mild");
  assert.equal(displayTier("moderate", null), "mild");
  assert.equal(displayTier("severe", "moderate"), "moderate");
  assert.equal(displayTier("severe", "severe"), "severe");
  assert.equal(displayTier("moderate", "severe"), "moderate", "a lower current level shows as it is");
  assert.equal(displayTier("mild", "severe"), "mild");
});

test("confirmation lasts 14 days; the highest confirmed level counts", () => {
  const rows = [
    row({ status: "confirmed", level: "moderate", confirmedAt: NOW - 2 * DAY }),
    row({ status: "confirmed", level: "severe", confirmedAt: NOW - 3 * DAY }),
  ];
  assert.equal(confirmedLevel(rows, NOW), "severe");
  assert.equal(confirmedLevel([row({ status: "confirmed", confirmedAt: NOW - CONFIRMATION_MS - 1 })], NOW), null);
  assert.equal(confirmedLevel([row({ status: "rejected", reviewedAt: NOW })], NOW), null);
});

test("label: pending wins, confirmed only while the level is up", () => {
  assert.equal(validationState("severe", null, true), "pending");
  assert.equal(validationState("severe", "moderate", true), "pending");
  assert.equal(validationState("moderate", "moderate", false), "confirmed");
  assert.equal(validationState("mild", "moderate", false), null);
  assert.equal(validationState("moderate", null, false), null);
});

test("rising to Moderate or Severe opens a review; Mild never does", () => {
  assert.deepEqual(nextPendingAction({ computedTier: "moderate", farms: 4, rows: [], now: NOW }), { kind: "create", level: "moderate" });
  assert.deepEqual(nextPendingAction({ computedTier: "severe", farms: 9, rows: [], now: NOW }), { kind: "create", level: "severe" });
  assert.deepEqual(nextPendingAction({ computedTier: "mild", farms: 1, rows: [], now: NOW }), { kind: "none" });
});

test("an open review follows the level: upgraded, not duplicated; expired if it drops to Mild", () => {
  const pending = row({ id: "p1", status: "pending", level: "moderate" });
  assert.deepEqual(nextPendingAction({ computedTier: "moderate", farms: 4, rows: [pending], now: NOW }), { kind: "none" });
  assert.deepEqual(nextPendingAction({ computedTier: "severe", farms: 9, rows: [pending], now: NOW }),
    { kind: "update", id: "p1", level: "severe" });
  assert.deepEqual(nextPendingAction({ computedTier: "mild", farms: 1, rows: [pending], now: NOW }), { kind: "expire", id: "p1" });
});

test("a confirmed level isn't reviewed again; a higher one is", () => {
  const confirmed = row({ status: "confirmed", level: "moderate", confirmedAt: NOW - DAY });
  assert.deepEqual(nextPendingAction({ computedTier: "moderate", farms: 4, rows: [confirmed], now: NOW }), { kind: "none" });
  assert.deepEqual(nextPendingAction({ computedTier: "severe", farms: 9, rows: [confirmed], now: NOW }), { kind: "create", level: "severe" });
  // Severe pending on top of a confirmed Moderate expires when the area falls back to Moderate.
  const pendingSevere = row({ id: "p2", status: "pending", level: "severe" });
  assert.deepEqual(nextPendingAction({ computedTier: "moderate", farms: 4, rows: [confirmed, pendingSevere], now: NOW }),
    { kind: "expire", id: "p2" });
  // After the confirmation lapses, a rise is reviewed again.
  const old = row({ status: "confirmed", level: "moderate", confirmedAt: NOW - CONFIRMATION_MS - DAY });
  assert.deepEqual(nextPendingAction({ computedTier: "moderate", farms: 4, rows: [old], now: NOW }), { kind: "create", level: "moderate" });
});

test("a rejection holds for 14 days, unless more farms report than the admin saw", () => {
  const rejected = row({ status: "rejected", level: "severe", reviewedAt: NOW - DAY, farmsAtReview: 6 });
  assert.equal(heldByRejection([rejected], "severe", 6, NOW), true);
  assert.equal(heldByRejection([rejected], "moderate", 5, NOW), true, "a rejected Severe also holds Moderate");
  assert.equal(heldByRejection([rejected], "severe", 7, NOW), false, "new evidence reopens review");
  assert.equal(heldByRejection([{ ...rejected, reviewedAt: NOW - REJECTION_HOLD_MS - 1 }], "severe", 6, NOW), false);
  const rejectedModerate = row({ status: "rejected", level: "moderate", reviewedAt: NOW - DAY, farmsAtReview: 4 });
  assert.equal(heldByRejection([rejectedModerate], "severe", 4, NOW), false, "a higher level is reviewed");
  assert.deepEqual(nextPendingAction({ computedTier: "severe", farms: 6, rows: [rejected], now: NOW }), { kind: "none" });
  assert.deepEqual(nextPendingAction({ computedTier: "severe", farms: 7, rows: [rejected], now: NOW }), { kind: "create", level: "severe" });
});
