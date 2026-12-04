import { v } from "convex/values";
import { internal } from "./_generated/api";
import { Doc, Id } from "./_generated/dataModel";
import { MutationCtx, QueryCtx, internalMutation, internalQuery } from "./_generated/server";
import { TEST_DOMAINS } from "./emailOtp";
import { BARANGAY_NEIGHBORS } from "./barangayNeighbors";
import {
  confirmedLevel, displayTier, nextPendingAction, validationState,
  type AlertLevel, type OutbreakDecision,
} from "./lib/outbreakValidation";
import type { OutbreakTier } from "./lib/outbreakRules";

export type { AlertLevel };

/**
 * Disease-level alerts, validated by an admin before anything is announced (instructor requirement):
 *  - a barangay + disease rising to MODERATE (2x its baseline) or SEVERE (3x) is only a potential
 *    outbreak: barangayStats.recompute calls raisePending, which opens (or updates) a "pending" row
 *    and emails the admins. No farmer is notified, and the maps show the area as "Under review"
 *    instead of its level (barangayStats.getAllStats caps the level at what an admin confirmed);
 *  - an admin reviews it on the admin site (admin.outbreakReview) and confirms or rejects it
 *    (admin.approveOutbreak / admin.rejectOutbreak, with the reviewer, time and remarks recorded);
 *  - only a confirmed one is shown at its level and sent to farmers (sendOutbreak), once:
 *    MODERATE as an awareness notice ("disease_awareness"), SEVERE as an outbreak warning
 *    ("outbreak_alert").
 * The rules (one open review per barangay + disease that follows its level, 14-day confirmation,
 * 14-day hold after a rejection unless more farms report) are in lib/outbreakValidation.ts.
 * Report-level validation still happens first: only verified reports count toward a level
 * (panel requirement D-07).
 *
 * Recipients: every active farmer whose profile is in that barangay or one that borders it
 * (BARANGAY_NEIGHBORS, generated from the boundary map, so it includes border barangays of the next
 * town). Profiles hold free-typed names ("Valencia") while outbreaks use the boundary file's
 * official ones ("City of Valencia"), so both sides are compared in a normalised form.
 */

/** The fixed message for each level; disease, place, confirmation date and precautions are filled in. */
const TEMPLATES: Record<AlertLevel, {
  type: string;
  title: (disease: string, barangay: string) => string;
  message: (disease: string, area: string) => string;
}> = {
  moderate: {
    type: "disease_awareness",
    title: (disease, barangay) => `Confirmed: ${disease} cases rising in ${barangay}`,
    message: (disease, area) =>
      `More corn farms than usual in ${area}, near you, have reported ${disease}. Check your field.`,
  },
  severe: {
    type: "outbreak_alert",
    title: (disease, barangay) => `Confirmed outbreak: ${disease} in ${barangay}`,
    message: (disease, area) =>
      `A ${disease} outbreak in ${area}, close to your farm, was confirmed. Inspect your crops and take precautions.`,
  },
};

/** "Dec 4, 2026" in Philippine time. */
export const phDate = (ms: number) =>
  new Date(ms).toLocaleDateString("en-US", { timeZone: "Asia/Manila", month: "short", day: "numeric", year: "numeric" });

/** The first one or two sentences of the disease's prevention steps (treatment guides), for the alert. */
async function precautionsFor(ctx: QueryCtx, diseaseCode: string): Promise<string | null> {
  const guide = await ctx.db.query("diseaseReferences").withIndex("by_code", (q) => q.eq("diseaseCode", diseaseCode)).unique();
  const text = guide?.preventionSteps.replace(/^\s*(\d+[.)]|[-•*])\s*/gm, "").replace(/\s+/g, " ").trim();
  if (!text) return null;
  const sentences = text.match(/[^.!?]+[.!?]+/g) ?? [text];
  let out = "";
  for (const sentence of sentences) {
    if (out && (out + sentence).length > 220) break;
    out += sentence;
  }
  return out.trim();
}

export const toDecision = (o: Doc<"outbreaks">): OutbreakDecision => ({
  id: o._id, status: o.status, level: o.level,
  confirmedAt: o.confirmedAt, reviewedAt: o.reviewedAt, farmsAtReview: o.farmsAtReview,
});

/** Outbreak rows of one barangay + disease, as the validation rules read them. */
export async function decisionsFor(ctx: QueryCtx, barangay: string, municipality: string, diseaseCode: string) {
  const rows = await ctx.db.query("outbreaks")
    .withIndex("by_area_disease", (q) => q.eq("barangay", barangay).eq("municipality", municipality).eq("diseaseCode", diseaseCode))
    .collect();
  // CLI test alerts ("manual") are not admin decisions.
  return rows.filter((o) => o.source === "automatic").map(toDecision);
}

/**
 * For the maps: the level each barangay + disease may show (capped at what an admin confirmed) and
 * whether it is under review.
 */
export async function validationIndex(ctx: QueryCtx) {
  const now = Date.now();
  const byKey = new Map<string, OutbreakDecision[]>();
  for (const o of await ctx.db.query("outbreaks").collect()) {
    if (o.source !== "automatic") continue; // CLI test alerts are not admin decisions
    const key = `${o.barangay}||${o.municipality}||${o.diseaseCode}`;
    byKey.set(key, [...(byKey.get(key) ?? []), toDecision(o)]);
  }
  return (barangay: string, municipality: string, diseaseCode: string, computed: OutbreakTier) => {
    const rows = byKey.get(`${barangay}||${municipality}||${diseaseCode}`) ?? [];
    const confirmed = confirmedLevel(rows, now);
    const pending = rows.find((r) => r.status === "pending");
    return {
      tier: displayTier(computed, confirmed),
      validation: validationState(computed, confirmed, !!pending),
      pendingLevel: pending?.level ?? null,
    };
  };
}

export const DISEASE_LABEL: Record<string, string> = {
  northern_leaf_blight: "Northern Leaf Blight",
  common_rust: "Common Rust",
  gray_leaf_spot: "Gray Leaf Spot",
};

const clean = (s: string) =>
  s.toLowerCase().replace(/\(pob\.?\)|\(capital\)/g, " ").replace(/[^a-z0-9ñ]+/g, " ").trim();

const normalizeMunicipality = (s: string) =>
  clean(s).replace(/^city of /, "").replace(/ city$/, "").trim();

/** Normalised "barangay|municipality" key used to match profiles against boundary names. */
export const areaKey = (barangay: string, municipality: string) =>
  `${clean(barangay)}|${normalizeMunicipality(municipality)}`;

/** True if the barangay exists in the bundled Bukidnon boundaries. */
export const isKnownBarangay = (barangay: string, municipality: string) =>
  `${barangay}||${municipality}` in BARANGAY_NEIGHBORS;

/** Joins disease names: "A", "A and B", "A, B and C". */
export function diseaseList(codes: string[]) {
  const names = codes.map((c) => DISEASE_LABEL[c] ?? c);
  return names.length <= 1 ? names.join("") : `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`;
}

/** Farmers in the barangay or a neighbouring one who can receive a push (active account + device). */
export async function recipientsFor(ctx: QueryCtx, barangay: string, municipality: string) {
  const neighbours = BARANGAY_NEIGHBORS[`${barangay}||${municipality}`] ?? [];
  const targets = new Set([
    areaKey(barangay, municipality),
    ...neighbours.map((key) => {
      const [b, m] = key.split("||");
      return areaKey(b, m);
    }),
  ]);
  // Full scan: the user table is small, and matching needs the normalised names anyway.
  const nearby = (await ctx.db.query("users").collect()).filter(
    (u) => u.accountStatus !== "suspended" && !!u.barangay && targets.has(areaKey(u.barangay, u.municipality ?? "")),
  );
  const withDevice: Doc<"users">[] = [];
  for (const user of nearby) {
    const devices = await ctx.db
      .query("deviceTokens")
      .withIndex("by_user", (q) => q.eq("userId", user._id))
      .collect();
    if (devices.some((d) => d.active)) withDevice.push(user);
  }
  return { nearby, withDevice };
}

/** The numbers behind a review, stored on it as `trigger` (the stats row keeps rolling afterwards). */
export type AlertSnapshot = {
  farms: number; farmers: number; baselineFarms: number; threshold: number; monitoringStatus: string; baselineSource?: string;
};

/**
 * Called by barangayStats.recompute on every recompute of a barangay + disease. Opens a review when
 * the level rises above what an admin confirmed, keeps an open review at the current level, or
 * expires it when the level drops back to Mild. Never notifies farmers.
 */
export async function raisePending(
  ctx: MutationCtx,
  { barangay, municipality, diseaseCode, tier, farms, snapshotFor }: {
    barangay: string; municipality: string; diseaseCode: string; tier: OutbreakTier; farms: number;
    snapshotFor: (level: AlertLevel) => AlertSnapshot;
  },
) {
  const rows = await decisionsFor(ctx, barangay, municipality, diseaseCode);
  const action = nextPendingAction({ computedTier: tier, farms, rows, now: Date.now() });
  if (action.kind === "none") return;
  if (action.kind === "expire") {
    await ctx.db.patch(action.id as Id<"outbreaks">, { status: "expired" });
    return;
  }
  const trigger = [{ diseaseCode, ...snapshotFor(action.level) }];
  if (action.kind === "update") {
    const id = action.id as Id<"outbreaks">;
    const before = await ctx.db.get(id);
    await ctx.db.patch(id, { level: action.level, trigger });
    // An upgrade to Severe is news for the reviewers; a downgrade isn't.
    if (action.level === "severe" && before?.level !== "severe") await emailReviewers(ctx, id);
    return;
  }
  const outbreakId = await ctx.db.insert("outbreaks", {
    barangay, municipality, diseaseCode, diseaseCodes: [diseaseCode], level: action.level,
    status: "pending", source: "automatic", declaredAt: Date.now(), trigger,
  });
  await emailReviewers(ctx, outbreakId);
}

async function emailReviewers(ctx: MutationCtx, outbreakId: Id<"outbreaks">) {
  await ctx.scheduler.runAfter(0, internal.sendEmail.sendOutbreakReview, { outbreakId });
}

/** Test cleanup (CLI only): `npx convex run outbreakAlerts:deleteOutbreaks "{outbreakIds:[...]}"`. */
export const deleteOutbreaks = internalMutation({
  args: { outbreakIds: v.array(v.string()) },
  handler: async (ctx, { outbreakIds }) => {
    for (const raw of outbreakIds) {
      const id = ctx.db.normalizeId("outbreaks", raw);
      if (id && (await ctx.db.get(id))) await ctx.db.delete(id);
    }
  },
});

/**
 * Notifies the farmers in the barangay and the bordering ones about a CONFIRMED outbreak, using its
 * level's template, the confirmation date and the disease's precautions. Scheduled by
 * admin.approveOutbreak (and devAccounts.sendTestAlert). Runs at most once per outbreak: `announcedAt`
 * is set here, and a second call does nothing.
 */
export const sendOutbreak = internalMutation({
  args: { outbreakId: v.id("outbreaks") },
  handler: async (ctx, { outbreakId }) => {
    const outbreak = await ctx.db.get(outbreakId);
    if (!outbreak || outbreak.status !== "confirmed" || outbreak.announcedAt !== undefined) return;
    const { barangay, municipality, diseaseCode, level } = outbreak;
    const template = TEMPLATES[level];
    const { nearby, withDevice } = await recipientsFor(ctx, barangay, municipality);

    const disease = DISEASE_LABEL[diseaseCode] ?? diseaseCode;
    const area = `${barangay}, ${municipality}`;
    const title = template.title(disease, barangay);
    const precautions = await precautionsFor(ctx, diseaseCode);
    const message = outbreak.message?.trim() || [
      template.message(disease, area),
      `Confirmed by CornGuard admins on ${phDate(outbreak.confirmedAt ?? Date.now())}.`,
      precautions ? `Precautions: ${precautions}` : null,
      "Open CornGuard > Guides for the full steps.",
    ].filter(Boolean).join(" ");
    for (const user of withDevice) {
      const notificationId: Id<"notifications"> = await ctx.db.insert("notifications", {
        recipientUserId: user._id,
        type: template.type,
        title,
        message,
        diseaseCode,
        deliveryStatus: "pending",
      });
      await ctx.scheduler.runAfter(0, internal.push.sendNotification, { notificationId });
    }
    await ctx.db.patch(outbreakId, { recipientsNotified: withDevice.length, announcedAt: Date.now() });
    console.log(`${level} outbreak confirmed: ${disease} in ${area} -> ${nearby.length} farmer(s) nearby, ${withDevice.length} notified`);
  },
});

/** Data for the "needs review" email to admins (sendEmail.sendOutbreakReview). */
export const reviewEmailData = internalQuery({
  args: { outbreakId: v.id("outbreaks") },
  handler: async (ctx, { outbreakId }) => {
    const o = await ctx.db.get(outbreakId);
    if (!o || o.status !== "pending") return null;
    const admins = (await ctx.db.query("users").collect())
      .filter((u) => u.role === "admin" && u.accountStatus !== "suspended" && !!u.email)
      .map((u) => u.email!.toLowerCase())
      // Demo / test addresses can't receive mail.
      .filter((e) => !TEST_DOMAINS.includes(e.split("@")[1] ?? ""));
    const t = o.trigger?.[0];
    return {
      admins,
      disease: DISEASE_LABEL[o.diseaseCode] ?? o.diseaseCode,
      barangay: o.barangay,
      municipality: o.municipality,
      level: o.level,
      detectedAt: phDate(o.declaredAt),
      farms: t?.farms ?? null,
      farmers: t?.farmers ?? null,
      baselineFarms: t?.baselineFarms ?? null,
      threshold: t?.threshold ?? null,
    };
  },
});
