// Admin validation of outbreaks: pure rules, no Convex imports (unit-tested in
// scripts/outbreak-validation.test.mts).
//
// A barangay + disease whose level rises to Moderate or Severe (lib/outbreakRules.classifyOutbreak)
// is only a POTENTIAL outbreak. It becomes an `outbreaks` row with status "pending" and nothing is
// announced: no farmer notification, and the maps don't show the level yet (they show "Under review").
// An admin then confirms or rejects it. Only a confirmed level is shown on the maps and sent to farmers.
//
//   pending   -> confirmed   admin approved: shown at that level, farmers notified once
//   pending   -> rejected    admin rejected with a reason: nothing shown or sent
//   pending   -> expired     the level dropped back to Mild before anyone reviewed it
//
// While pending, the row follows the area's current level (Moderate -> Severe upgrades the same row;
// it is never duplicated).

import type { OutbreakTier } from "./outbreakRules";

export type AlertLevel = "moderate" | "severe";
export type OutbreakStatus = "pending" | "confirmed" | "rejected" | "expired";

/** The parts of an `outbreaks` row (one barangay + one disease) these rules read. */
export type OutbreakDecision = {
  id: string;
  status: OutbreakStatus;
  level: AlertLevel;
  confirmedAt?: number;
  reviewedAt?: number;
  /** Farms in the area when the admin decided (a rejection reopens only with more farms than this). */
  farmsAtReview?: number;
};

const DAY_MS = 24 * 60 * 60 * 1000;
/** A confirmed level stays confirmed this long: a dip and re-rise within it shows directly, no re-alert. */
export const CONFIRMATION_MS = 14 * DAY_MS;
/** After a rejection, the same (or a lower) level isn't raised again this long, unless farms increase. */
export const REJECTION_HOLD_MS = 14 * DAY_MS;

const RANK: Record<OutbreakTier, number> = { mild: 0, moderate: 1, severe: 2 };

/** Highest level an admin confirmed for this area + disease within CONFIRMATION_MS, or null. */
export function confirmedLevel(rows: OutbreakDecision[], now: number): AlertLevel | null {
  let best: AlertLevel | null = null;
  for (const r of rows) {
    if (r.status !== "confirmed" || (r.confirmedAt ?? 0) < now - CONFIRMATION_MS) continue;
    if (best === null || RANK[r.level] > RANK[best]) best = r.level;
  }
  return best;
}

/** The level the maps may show: the computed level, but never above what an admin confirmed. */
export function displayTier(computed: OutbreakTier, confirmed: AlertLevel | null): OutbreakTier {
  const cap = confirmed ?? "mild";
  return RANK[computed] <= RANK[cap] ? computed : cap;
}

/** What the maps label the area with, next to displayTier. */
export function validationState(
  computed: OutbreakTier,
  confirmed: AlertLevel | null,
  hasPending: boolean,
): "pending" | "confirmed" | null {
  if (hasPending) return "pending";
  if (confirmed !== null && computed !== "mild") return "confirmed";
  return null;
}

/** True if an admin rejected this level (or a higher one) recently and no new farms have reported since. */
export function heldByRejection(rows: OutbreakDecision[], level: AlertLevel, farms: number, now: number): boolean {
  return rows.some((r) =>
    r.status === "rejected" &&
    (r.reviewedAt ?? 0) >= now - REJECTION_HOLD_MS &&
    RANK[r.level] >= RANK[level] &&
    farms <= (r.farmsAtReview ?? Number.POSITIVE_INFINITY));
}

export type PendingAction =
  | { kind: "none" }
  | { kind: "create"; level: AlertLevel }
  | { kind: "update"; id: string; level: AlertLevel }
  | { kind: "expire"; id: string };

/**
 * Called on every recompute of a barangay + disease with its current level, farm count and its
 * outbreak rows. Decides whether a review is needed (create), the open one follows the level
 * (update), or the open one is no longer needed (expire).
 */
export function nextPendingAction(input: {
  computedTier: OutbreakTier;
  farms: number;
  rows: OutbreakDecision[];
  now: number;
}): PendingAction {
  const { computedTier, farms, rows, now } = input;
  const confirmed = confirmedLevel(rows, now);
  // A review is needed only for a level above what is already confirmed.
  const needs: AlertLevel | null =
    computedTier !== "mild" && RANK[computedTier] > RANK[confirmed ?? "mild"] ? computedTier : null;
  const pending = rows.find((r) => r.status === "pending");
  if (pending) {
    if (needs === null) return { kind: "expire", id: pending.id };
    if (needs !== pending.level) return { kind: "update", id: pending.id, level: needs };
    return { kind: "none" };
  }
  if (needs === null || heldByRejection(rows, needs, farms, now)) return { kind: "none" };
  return { kind: "create", level: needs };
}
