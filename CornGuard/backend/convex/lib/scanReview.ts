/**
 * Which shared scans are verified automatically and which wait for an admin (and why).
 *
 * One place for the rule, so `diagnosisRecords.share` (decides) and `admin.listRecords` (explains to
 * the admin) can't drift apart. Pure functions: unit-tested in scripts/scan-review.test.mts.
 *
 * Cut-off: 80% for model v5, from the 56-image test in SCAN_REVIEW_THRESHOLD.md (2026-12-04): at 60%
 * 5 of 49 auto-verified scans were wrong, at 80% 1 of 35. DEVELOPMENT VALUE — decision gate D-07
 * needs an agricultural expert or the adviser to approve it, then a field test with expert labels.
 * KEEP IN SYNC with ConfidenceBand.AUTO_VERIFY_AT in the Android app.
 */

/** Shares at or above this confidence (with a photo, recent) are verified automatically. */
export const AUTO_VERIFY_CONFIDENCE = 0.8;

const DAY_MS = 24 * 60 * 60 * 1000;
/** Scans captured longer than this before sharing never auto-verify (outside the outbreak window). */
export const AUTO_VERIFY_MAX_AGE_MS = 14 * DAY_MS;

export type ReviewReason = "low_confidence" | "no_photo" | "old_scan";

export type ReviewInput = {
  /** Model confidence, 0.0–1.0. */
  confidence: number;
  hasPhoto: boolean;
  /** Epoch ms the photo was taken (phone clock). */
  capturedAt: number;
  /** Epoch ms the scan reached the server. */
  sharedAt: number;
};

/** Why a shared scan waits for an admin. Empty = it is verified automatically. */
export function reviewReasons({ confidence, hasPhoto, capturedAt, sharedAt }: ReviewInput): ReviewReason[] {
  const reasons: ReviewReason[] = [];
  if (!(confidence >= AUTO_VERIFY_CONFIDENCE)) reasons.push("low_confidence");
  if (!hasPhoto) reasons.push("no_photo");
  if (capturedAt < sharedAt - AUTO_VERIFY_MAX_AGE_MS) reasons.push("old_scan");
  return reasons;
}

export function autoVerifies(input: ReviewInput): boolean {
  return reviewReasons(input).length === 0;
}
