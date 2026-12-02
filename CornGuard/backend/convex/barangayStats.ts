import { v } from "convex/values";
import { internal } from "./_generated/api";
import { MutationCtx, QueryCtx, internalMutation, query } from "./_generated/server";
import { Doc, Id } from "./_generated/dataModel";
import { currentUserId } from "./lib/access";
import {
  BaselineSource, OUTBREAK_RULES, WEEK_MS, classifyOutbreak, farmUnit, heatIntensity, mayBorrowBaseline, monitoringStatus,
  neighbourhoodWeeks,
  weeklyBaseline, weightOf,
} from "./lib/outbreakRules";
import { BARANGAY_NEIGHBORS } from "./barangayNeighbors";
import { DISEASE_LABEL, raisePending, validationIndex } from "./outbreakAlerts";

/**
 * Barangay-level outbreak level for the heatmap, originally ported from caps 3. Only verified
 * reports from active accounts count. A barangay is first watched until it has enough data
 * ("collecting", outbreak status Undetermined, no alerts); after that, the farms reporting a
 * disease in the last 7 days are compared with the barangay's rolling weekly baseline for it,
 * following the WHO / DA-BPI definition of an outbreak. Rule: lib/outbreakRules.ts; method and
 * sources: docs/OUTBREAK_DETECTION_METHOD.md.
 */
export const WINDOW_MS = OUTBREAK_RULES.windowDays * 24 * 60 * 60 * 1000; // rolling 7-day window
/** Map markers stay visible for 4 weeks (faded once they no longer count), then disappear. */
export const RECENT_MS = 28 * 24 * 60 * 60 * 1000;

export const HEALTHY = "healthy";
/** Every code a shared scan can have; all of them show the barangay is actively scanning. */
const ALL_CODES = [HEALTHY, ...Object.keys(DISEASE_LABEL)];

/** Schedules a recompute for the area/disease a record belongs to (no-op if not mappable). */
export async function scheduleRecompute(
  ctx: MutationCtx,
  record: { barangay: string; municipality: string; diseaseCode: string },
) {
  if (!record.barangay || record.diseaseCode === HEALTHY) return;
  await ctx.scheduler.runAfter(0, internal.barangayStats.recompute, {
    barangay: record.barangay,
    municipality: record.municipality,
    diseaseCode: record.diseaseCode,
  });
}

/**
 * One barangay's verified history for a disease: its reports in the current 7 days, distinct farms
 * in each baseline week (and whether the barangay scanned anything at all that week), its scan count
 * over those weeks, and its first verified scan ever.
 */
export async function areaHistory(
  ctx: QueryCtx,
  { barangay, municipality, diseaseCode, windowStart, isSuspended }: {
    barangay: string; municipality: string; diseaseCode: string; windowStart: number;
    isSuspended: (userId: Id<"users">) => Promise<boolean>;
  },
) {
  const weeks = OUTBREAK_RULES.baselineWeeks;
  // The current 7 days plus the baseline weeks before them.
  const since = windowStart - weeks * WEEK_MS;
  /** 0 = the current 7 days, 1..weeks = the baseline weeks (1 = the week just before). */
  const weekOf = (t: number) => (t >= windowStart ? 0 : Math.floor((windowStart - t) / WEEK_MS) + 1);
  const verifiedFor = (code: string) => ctx.db
    .query("diagnosisRecords")
    .withIndex("by_area_disease_status_time", (q) => q.eq("barangay", barangay).eq("municipality", municipality)
      .eq("diseaseCode", code).eq("verificationStatus", "verified").gte("capturedAt", since))
    .collect();

  // This disease: the current 7 days, and distinct farms in each baseline week.
  const inWindow: Doc<"diagnosisRecords">[] = [];
  // Farms (lib/outbreakRules.farmUnit: the scan's farm, else its account) per week.
  const weekFarms = Array.from({ length: weeks + 1 }, () => new Set<string>());
  // The disease's own scans in the baseline weeks, and who and which farms they came from.
  let baselineScans = 0;
  const baselineFarmers = new Set<Id<"users">>();
  const baselineFarmUnits = new Set<string>();
  for (const r of await verifiedFor(diseaseCode)) {
    if (await isSuspended(r.userId)) continue;
    const w = weekOf(r.capturedAt);
    if (w === 0) inWindow.push(r);
    if (w <= weeks) weekFarms[w].add(farmUnit(r));
    if (w >= 1 && w <= weeks) {
      baselineScans++;
      baselineFarmers.add(r.userId);
      baselineFarmUnits.add(farmUnit(r));
    }
  }
  // Scanning activity of any kind (healthy included): which baseline weeks have data at all, how
  // many scans there were, and when the barangay first shared a verified scan.
  const weekScans = new Array<number>(weeks + 1).fill(0);
  let firstScanAt: number | null = null;
  // Its first verified disease report (any disease, not healthy): starts the wait before borrowing.
  let firstDiseaseAt: number | null = null;
  for (const code of ALL_CODES) {
    for (const r of await verifiedFor(code)) {
      if (!(await isSuspended(r.userId))) weekScans[weekOf(r.capturedAt)]++;
    }
    const first = await ctx.db
      .query("diagnosisRecords")
      .withIndex("by_area_disease_status_time", (q) => q.eq("barangay", barangay).eq("municipality", municipality)
        .eq("diseaseCode", code).eq("verificationStatus", "verified"))
      .order("asc")
      .first();
    if (first && (firstScanAt === null || first.capturedAt < firstScanAt)) firstScanAt = first.capturedAt;
    if (first && code !== HEALTHY && (firstDiseaseAt === null || first.capturedAt < firstDiseaseAt)) {
      firstDiseaseAt = first.capturedAt;
    }
  }
  return {
    inWindow,
    baselineWeeks: weekFarms.slice(1).map((farms, i) => ({ hasData: weekScans[i + 1] > 0, farms: farms.size })),
    historyScans: weekScans.slice(1).reduce((a, b) => a + b, 0),
    firstScanAt,
    firstDiseaseAt,
    lastWeekFarms: weekFarms[1].size,
    baselineScans,
    baselineFarmers: baselineFarmers.size,
    baselineFarmsCovered: baselineFarmUnits.size,
  };
}

/** Recompute the severity row for one barangay + municipality + disease. */
export const recompute = internalMutation({
  args: { barangay: v.string(), municipality: v.string(), diseaseCode: v.string() },
  handler: async (ctx, { barangay, municipality, diseaseCode }) => {
    const now = Date.now();
    const windowStart = now - WINDOW_MS;

    // Reports from suspended accounts don't count (admin.setAccountStatus triggers a recompute).
    const suspended = new Map<Id<"users">, boolean>();
    const isSuspended = async (userId: Id<"users">) => {
      if (!suspended.has(userId)) suspended.set(userId, (await ctx.db.get(userId))?.accountStatus === "suspended");
      return suspended.get(userId)!;
    };
    const history = (b: string, m: string) => areaHistory(ctx, { barangay: b, municipality: m, diseaseCode, windowStart, isSuspended });

    // The barangay's own history first.
    const own = await history(barangay, municipality);
    const { inWindow } = own;
    let { baseline: baselineFarms, dataWeeks, excludedWeeks } = weeklyBaseline(own.baselineWeeks);
    let historyScans = own.historyScans;
    const firstScanAt = own.firstScanAt;
    let status = monitoringStatus({ firstScanAt, historyScans, dataWeeks, now });
    let baselineSource: BaselineSource = "own";
    let neighbourAreas: number | undefined;

    // Still not enough data of its own 4 weeks after its first disease report: borrow the
    // neighbourhood's (it + bordering barangays), averaged per active barangay. Before that it
    // collects its own data (lib/outbreakRules.mayBorrowBaseline). Only the baseline is borrowed;
    // this week's farms are still its own.
    if (status === "collecting" && mayBorrowBaseline(own.firstDiseaseAt, now)) {
      const areas = [own];
      for (const key of BARANGAY_NEIGHBORS[`${barangay}||${municipality}`] ?? []) {
        const [b, m] = key.split("||");
        areas.push(await history(b, m));
      }
      const active = areas.filter((a) => a.baselineWeeks.some((w) => w.hasData));
      const pooled = neighbourhoodWeeks(areas.map((a) => a.baselineWeeks));
      const pooledBaseline = weeklyBaseline(pooled.weeks);
      const pooledScans = active.reduce((sum, a) => sum + a.historyScans, 0);
      const firsts = areas.map((a) => a.firstScanAt).filter((t): t is number => t !== null);
      const pooledFirst = firsts.length ? Math.min(...firsts) : null;
      const pooledStatus = monitoringStatus({
        firstScanAt: pooledFirst, historyScans: pooledScans, dataWeeks: pooledBaseline.dataWeeks, now,
      });
      if (pooledStatus !== "collecting") {
        ({ baseline: baselineFarms, dataWeeks, excludedWeeks } = pooledBaseline);
        historyScans = pooledScans;
        status = "provisional"; // a borrowed baseline is never "established"
        baselineSource = "neighbours";
        neighbourAreas = pooled.activeAreas;
      }
    }

    const weightedScore = inWindow.reduce((sum, r) => sum + weightOf(r.confidence), 0);
    const distinctFarms = new Set(inWindow.map(farmUnit)).size;
    // Different farmers (accounts) behind those farms: one farmer alone can't raise a level.
    const distinctFarmers = new Set(inWindow.map((r) => r.userId)).size;
    const { tier: severityTier, moderateAt, severeAt } = classifyOutbreak({
      farms: distinctFarms,
      farmers: distinctFarmers,
      score: weightedScore,
      baseline: baselineFarms,
      status,
    });

    const existing = await ctx.db
      .query("barangayDiseaseStats")
      .withIndex("by_area_disease", (q) =>
        q.eq("barangay", barangay).eq("municipality", municipality).eq("diseaseCode", diseaseCode),
      )
      .unique();
    const justBecameSevere = severityTier === "severe" && existing?.severityTier !== "severe";

    const row = {
      barangay,
      municipality,
      diseaseCode,
      windowStart,
      windowEnd: now,
      weightedScore,
      distinctFarms,
      distinctFarmers,
      rawReportCount: inWindow.length,
      usualFarms: undefined,
      monitoringStatus: status,
      baselineFarms,
      excludedWeeks,
      baselineSource,
      neighbourAreas,
      lastWeekFarms: own.lastWeekFarms,
      // The barangay's own baseline data for this disease (admin Baselines panel).
      baselineScans: own.baselineScans,
      baselineFarmers: own.baselineFarmers,
      baselineFarmsCovered: own.baselineFarmsCovered,
      dataWeeks,
      historyScans,
      monitoringSince: firstScanAt ?? undefined,
      moderateAt,
      severeAt,
      severityTier,
      isActiveOutbreak: severityTier === "severe",
      outbreakDeclaredAt: justBecameSevere ? now : existing?.outbreakDeclaredAt,
      lastUpdated: now,
    };
    if (existing) {
      await ctx.db.patch(existing._id, row);
    } else if (inWindow.length > 0 || status !== "collecting") {
      // Also kept with no reports this week once the baseline exists, for the admin map's usual levels.
      await ctx.db.insert("barangayDiseaseStats", row);
    }
    // Admin validation (outbreakAlerts.raisePending): a level above what an admin confirmed opens a
    // review ("pending") instead of alerting farmers; an open review follows the level, and expires if
    // it drops back to Mild. Nothing happens while the barangay is still collecting data
    // (classifyOutbreak keeps it Mild then).
    if (status !== "collecting" || existing) {
      await raisePending(ctx, {
        barangay, municipality, diseaseCode, tier: severityTier, farms: distinctFarms,
        // Why it was flagged, kept on the review (this row's numbers keep rolling afterwards).
        snapshotFor: (level) => ({
          farms: distinctFarms,
          farmers: distinctFarmers,
          baselineFarms,
          threshold: (level === "severe" ? severeAt : moderateAt) ?? 0,
          monitoringStatus: status,
          baselineSource,
        }),
      });
    }
  },
});

/** Daily decay: re-evaluate every row so reports older than the window drop out. */
export const recomputeAll = internalMutation({
  args: {},
  handler: async (ctx) => {
    for (const row of await ctx.db.query("barangayDiseaseStats").collect()) {
      await ctx.scheduler.runAfter(0, internal.barangayStats.recompute, {
        barangay: row.barangay,
        municipality: row.municipality,
        diseaseCode: row.diseaseCode,
      });
    }
  },
});

/**
 * Severity rows for the heatmap (signed-in users). Rows with no reports left in the window are dropped,
 * unless includeBaselines (admin map): then rows of barangays with a baseline stay, to show usual levels.
 * The app calls it without arguments.
 */
export const getAllStats = query({
  args: { includeBaselines: v.optional(v.boolean()) },
  handler: async (ctx, { includeBaselines }) => {
    if (!(await currentUserId(ctx))) return [];
    const rows = await ctx.db.query("barangayDiseaseStats").collect();
    // Admin validation: the maps never show a level an admin hasn't confirmed. `severityTier` is the
    // shown level (older apps read only this, so they never show red before approval);
    // `computedTier` is the calculated one and `validation` says if it is under review.
    const validate = await validationIndex(ctx);
    return rows
      .filter((r) => r.rawReportCount > 0 ||
        (includeBaselines === true && (r.monitoringStatus ?? "collecting") !== "collecting"))
      .map((r) => ({ r, v: validate(r.barangay, r.municipality, r.diseaseCode, r.severityTier) }))
      .map(({ r, v }) => ({
        barangay: r.barangay,
        municipality: r.municipality,
        diseaseCode: r.diseaseCode,
        severityTier: v.tier,
        computedTier: r.severityTier,
        validation: v.validation,
        pendingLevel: v.pendingLevel,
        weightedScore: r.weightedScore,
        distinctFarms: r.distinctFarms,
        rawReportCount: r.rawReportCount,
        // Rows from before baseline monitoring read as "collecting" until the next recompute.
        monitoringStatus: r.monitoringStatus ?? "collecting",
        baselineFarms: r.baselineFarms ?? null,
        excludedWeeks: r.excludedWeeks ?? 0,
        baselineSource: r.baselineSource ?? "own",
        neighbourAreas: r.neighbourAreas ?? null,
        lastWeekFarms: r.lastWeekFarms ?? null,
        dataWeeks: r.dataWeeks ?? 0,
        historyScans: r.historyScans ?? 0,
        monitoringSince: r.monitoringSince ?? null,
        moderateAt: r.moderateAt ?? null,
        severeAt: r.severeAt ?? null,
        // A confirmed Severe level only.
        isActiveOutbreak: v.tier === "severe",
        // Fixed-scale map heat (lib/outbreakRules.heatIntensity); null while collecting data.
        intensity: heatIntensity({
          tier: v.tier,
          status: r.monitoringStatus ?? "collecting",
          farms: r.distinctFarms,
          moderateAt: r.moderateAt ?? null,
          severeAt: r.severeAt ?? null,
        }),
        lastUpdated: r.lastUpdated,
        // Admin only (the app's response keeps its shape): what the baseline was built from.
        ...(includeBaselines === true ? {
          baselineScans: r.baselineScans ?? null,
          baselineFarmers: r.baselineFarmers ?? null,
          baselineFarmsCovered: r.baselineFarmsCovered ?? null,
          distinctFarmers: r.distinctFarmers ?? null,
        } : {}),
      }));
  },
});
