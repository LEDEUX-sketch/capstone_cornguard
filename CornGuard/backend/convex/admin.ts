import { ConvexError, v } from "convex/values";
import { Doc, Id } from "./_generated/dataModel";
import { QueryCtx, internalMutation, mutation, query } from "./_generated/server";
import { HEALTHY, scheduleRecompute } from "./barangayStats";
import { logVerification } from "./lib/verificationLog";
import { aggregateWeekly, weekStarts, type WeeklyInput } from "./lib/weeklyReports";
import { recentDiseaseReports, stageOf } from "./diagnosisRecords";
import { requireAdmin } from "./lib/access";
import { isDataPoorCluster } from "./lib/outbreakRules";
import { resolveOpenReports } from "./reports";
import { moderationStatus, reportTargetType, verificationStatus } from "./schema";

const reviewStatus = v.union(v.literal("verified"), v.literal("rejected"));

export const setRecordVerification = mutation({
  args: { recordId: v.string(), status: reviewStatus },
  handler: async (ctx, { recordId, status }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("diagnosisRecords", recordId);
    const record = id ? await ctx.db.get(id) : null;
    if (!id || !record) throw new ConvexError("Record not found.");
    if (status === "verified" && (!record.barangay.trim() || !record.municipality.trim())) {
      throw new ConvexError("This scan has no location, so it can't be placed on the map. Reject it instead.");
    }
    if (record.verificationStatus === status) return; // already so: no change, nothing to log
    await ctx.db.patch(id, { verificationStatus: status, verifiedBy: admin._id, verifiedAt: Date.now() });
    await logVerification(ctx, {
      targetType: "diagnosisRecord", targetId: id, fromStatus: record.verificationStatus, toStatus: status,
      reason: "admin_review", actorId: admin._id,
    });
    await scheduleRecompute(ctx, record); // heatmap severity changes with verification
  },
});

export const setPostVerification = mutation({
  args: { postId: v.string(), status: reviewStatus },
  handler: async (ctx, { postId, status }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("communityPosts", postId);
    const post = id ? await ctx.db.get(id) : null;
    if (!id || !post) throw new ConvexError("Post not found.");
    if (post.verificationStatus === status) return;
    await ctx.db.patch(id, { verificationStatus: status, verifiedBy: admin._id, verifiedAt: Date.now() });
    await logVerification(ctx, {
      targetType: "communityPost", targetId: id, fromStatus: post.verificationStatus, toStatus: status,
      reason: "admin_review", actorId: admin._id,
    });
  },
});

/**
 * One scan's or post's verification history, oldest first (the append-only `verificationEvents`).
 * Items shared before the trail existed only show changes made since; their current status (and
 * last reviewer, if any) is still on the item itself.
 */
export const verificationHistory = query({
  args: { targetType: v.union(v.literal("diagnosisRecord"), v.literal("communityPost")), targetId: v.string() },
  handler: async (ctx, { targetType, targetId }) => {
    await requireAdmin(ctx);
    const events = await ctx.db
      .query("verificationEvents")
      .withIndex("by_target", (q) => q.eq("targetType", targetType).eq("targetId", targetId))
      .take(200);
    const names = new Map<Id<"users">, string>();
    const out = [];
    for (const e of events) {
      let actorName: string | null = null;
      if (e.actorId) {
        if (!names.has(e.actorId)) names.set(e.actorId, nameOf(await ctx.db.get(e.actorId)));
        actorName = names.get(e.actorId)!;
      }
      out.push({
        eventId: e._id, at: e.at, fromStatus: e.fromStatus ?? null, toStatus: e.toStatus, reason: e.reason, actorName,
      });
    }
    return out;
  },
});

/**
 * Verified disease reports (never Healthy, never from suspended accounts — the same set the map and
 * outbreak engine count) grouped by PHT week, barangay and disease, for the dashboard's weekly chart
 * and its CSV export. `endAt` is the client's "now" (queries must not read the clock).
 */
export const weeklyReports = query({
  args: { weeks: v.number(), endAt: v.number() },
  handler: async (ctx, { weeks, endAt }) => {
    await requireAdmin(ctx);
    const starts = weekStarts(endAt, weeks);
    const from = starts[0];
    // by_status is ordered by share time, which is never before capture (minus clock skew), so
    // stop at the first record shared well before the window.
    const SKEW_MS = 5 * 60 * 1000;
    const records: WeeklyInput[] = [];
    const suspended = new Map<Id<"users">, boolean>();
    let scanned = 0;
    for await (const r of ctx.db
      .query("diagnosisRecords")
      .withIndex("by_status", (q) => q.eq("verificationStatus", "verified"))
      .order("desc")) {
      if (r._creationTime < from - SKEW_MS || ++scanned > WEEKLY_MAX_SCAN) break;
      if (r.diseaseCode === HEALTHY || r.capturedAt < from) continue;
      if (!suspended.has(r.userId)) suspended.set(r.userId, (await ctx.db.get(r.userId))?.accountStatus === "suspended");
      if (suspended.get(r.userId)) continue;
      records.push({
        userId: r.userId, farmId: r.farmId ?? null, diseaseCode: r.diseaseCode, barangay: r.barangay, municipality: r.municipality, capturedAt: r.capturedAt,
      });
    }
    return { weekStarts: starts, rows: aggregateWeekly(records, starts), truncated: scanned > WEEKLY_MAX_SCAN };
  },
});

/** Upper bound on records one weekly-report request reads (capstone scale; the UI says when it's hit). */
const WEEKLY_MAX_SCAN = 5000;

export const setPostModeration = mutation({
  args: { postId: v.string(), status: moderationStatus },
  handler: async (ctx, { postId, status }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("communityPosts", postId);
    if (!id || !(await ctx.db.get(id))) throw new ConvexError("Post not found.");
    await ctx.db.patch(id, { moderationStatus: status });
    // Taking it down answers any open reports on it.
    if (status !== "visible") await resolveOpenReports(ctx, "post", id, "actioned", admin._id);
  },
});

export const setCommentModeration = mutation({
  args: { commentId: v.string(), status: moderationStatus },
  handler: async (ctx, { commentId, status }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("comments", commentId);
    if (!id || !(await ctx.db.get(id))) throw new ConvexError("Comment not found.");
    await ctx.db.patch(id, { moderationStatus: status });
    if (status !== "visible") await resolveOpenReports(ctx, "comment", id, "actioned", admin._id);
  },
});

export const setAccountStatus = mutation({
  args: { userId: v.string(), status: v.union(v.literal("active"), v.literal("suspended")) },
  handler: async (ctx, { userId, status }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("users", userId);
    if (!id || !(await ctx.db.get(id))) throw new ConvexError("User not found.");
    if (id === admin._id && status === "suspended") throw new ConvexError("You can't suspend your own account.");
    await ctx.db.patch(id, { accountStatus: status });
    // A suspended user's reports stop counting toward outbreak severity (and count again if reactivated).
    const records = await ctx.db.query("diagnosisRecords").withIndex("by_user", (q) => q.eq("userId", id)).collect();
    const areas = new Map(records.map((r) => [`${r.barangay}|${r.municipality}|${r.diseaseCode}`, r]));
    for (const r of areas.values()) await scheduleRecompute(ctx, r);
  },
});

/** Only an existing admin can promote another user (formerly the promoteToAdmin callable). */
export const promoteToAdmin = mutation({
  args: { userId: v.string() },
  handler: async (ctx, { userId }) => {
    await requireAdmin(ctx);
    const id = ctx.db.normalizeId("users", userId);
    if (!id || !(await ctx.db.get(id))) throw new ConvexError("User not found.");
    await ctx.db.patch(id, { role: "admin" });
  },
});

/**
 * Creates the very first admin. Not callable from the app — run once from a terminal:
 *   npx convex run admin:bootstrapFirstAdmin '{"email":"you@example.com"}'
 */
export const bootstrapFirstAdmin = internalMutation({
  args: { email: v.string() },
  handler: async (ctx, { email }) => {
    const user = await ctx.db
      .query("users")
      .withIndex("email", (q) => q.eq("email", email))
      .unique();
    if (!user) throw new ConvexError(`No account registered with ${email}.`);
    await ctx.db.patch(user._id, { role: "admin" });
    return user._id;
  },
});

// ------------------------------------------------------------------------------------------------
// Admin website (admin-web/) — lists and outbreak review. Everything requires an admin account.
// ------------------------------------------------------------------------------------------------

const nameOf = (u: Doc<"users"> | null) => u?.name ?? u?.email ?? "Unknown";

/** Dashboard counters. */
/** A stats row that is a data-poor cluster (lib/outbreakRules.isDataPoorCluster). */
function isClusterRow(s: Doc<"barangayDiseaseStats">) {
  return isDataPoorCluster({
    farms: s.distinctFarms, farmers: s.distinctFarmers ?? s.distinctFarms, score: s.weightedScore,
    status: s.monitoringStatus ?? "collecting",
  });
}

/**
 * Clusters in areas with no baseline, not even one borrowed from the bordering barangays: as many
 * farms in 7 days as Severe needs, but nothing is known about what is normal there, so no alert was
 * sent automatically. Listed for an admin to review the scans.
 */
export const dataPoorClusters = query({
  args: {},
  handler: async (ctx) => {
    await requireAdmin(ctx);
    return (await ctx.db.query("barangayDiseaseStats").collect())
      .filter(isClusterRow)
      .sort((a, b) => b.distinctFarms - a.distinctFarms)
      .map((s) => ({
        barangay: s.barangay, municipality: s.municipality, diseaseCode: s.diseaseCode,
        farms: s.distinctFarms, reports: s.rawReportCount, score: s.weightedScore, lastUpdated: s.lastUpdated,
      }));
  },
});

/**
 * Admin-only twin of `diagnosisRecords.mapReports`: same verified, last-28-days disease reports,
 * but at full precision — exact farm coordinates and the reporter's real name — for cluster
 * investigation and dispute resolution. The general map never returns this; see the privacy note
 * on `diagnosisRecords.mapReports`.
 */
export const mapReports = query({
  args: {},
  handler: async (ctx) => {
    await requireAdmin(ctx);
    const records = await recentDiseaseReports(ctx, undefined);
    const names = new Map<Id<"users">, string>();
    const out = [];
    for (const r of records) {
      if (r.latitude === undefined || r.longitude === undefined) continue;
      let farmerName = names.get(r.userId);
      if (farmerName === undefined) {
        farmerName = nameOf(await ctx.db.get(r.userId));
        names.set(r.userId, farmerName);
      }
      out.push({
        stage: stageOf(r.capturedAt),
        recordId: r._id,
        diseaseCode: r.diseaseCode,
        confidence: r.confidence,
        capturedAt: r.capturedAt,
        latitude: r.latitude,
        longitude: r.longitude,
        barangay: r.barangay,
        municipality: r.municipality,
        farmerName,
      });
    }
    return out;
  },
});

export const stats = query({
  args: {},
  handler: async (ctx) => {
    await requireAdmin(ctx);
    const [users, records, posts, outbreaks, sev, openReports] = await Promise.all([
      ctx.db.query("users").collect(),
      ctx.db.query("diagnosisRecords").collect(),
      ctx.db.query("communityPosts").collect(),
      ctx.db.query("outbreaks").withIndex("by_status", (q) => q.eq("status", "sent")).collect(),
      ctx.db.query("barangayDiseaseStats").collect(),
      ctx.db.query("reports").withIndex("by_status", (q) => q.eq("status", "open")).collect(),
    ]);
    const count = <T,>(xs: T[], f: (x: T) => boolean) => xs.filter(f).length;
    return {
      users: users.length,
      admins: count(users, (u) => u.role === "admin"),
      suspendedUsers: count(users, (u) => u.accountStatus === "suspended"),
      scans: records.length,
      scansUnverified: count(records, (r) => r.verificationStatus === "unverified"),
      scansVerified: count(records, (r) => r.verificationStatus === "verified"),
      scansRejected: count(records, (r) => r.verificationStatus === "rejected"),
      posts: posts.length,
      postsUnverified: count(posts, (p) => p.verificationStatus === "unverified" && p.moderationStatus === "visible"),
      // Automatic alerts sent in the last 14 days (informational: nothing waits for an admin).
      alertsSent: count(outbreaks, (o) => o.declaredAt >= Date.now() - 14 * 24 * 60 * 60 * 1000),
      severeAreas: count(sev, (s) => s.severityTier === "severe" && s.rawReportCount > 0),
      // Clusters in areas with no baseline (not even borrowed): no alert was sent, an admin should look.
      dataPoorClusters: count(sev, isClusterRow),
      // Distinct reported items awaiting review, not individual reports.
      reportsOpen: new Set(openReports.map((r) => `${r.targetType}:${r.targetId}`)).size,
    };
  },
});

/** Shared scans for review (newest first), with photo and reporter. */
export const listRecords = query({
  args: { status: v.optional(verificationStatus), userId: v.optional(v.string()), limit: v.optional(v.number()) },
  handler: async (ctx, { status, userId, limit }) => {
    await requireAdmin(ctx);
    const uid = userId ? ctx.db.normalizeId("users", userId) : null;
    if (userId && !uid) return [];
    const rows = uid
      ? (await ctx.db.query("diagnosisRecords").withIndex("by_user", (q) => q.eq("userId", uid)).order("desc").collect())
          .filter((r) => !status || r.verificationStatus === status)
      : status
        ? await ctx.db.query("diagnosisRecords").withIndex("by_status", (q) => q.eq("verificationStatus", status)).order("desc").take(limit ?? 200)
        : await ctx.db.query("diagnosisRecords").order("desc").take(limit ?? 200);
    return await Promise.all(rows.map(async (r) => {
      const [user, verifier] = await Promise.all([ctx.db.get(r.userId), r.verifiedBy ? ctx.db.get(r.verifiedBy) : null]);
      return {
        recordId: r._id, userId: r.userId, userName: nameOf(user), userSuspended: user?.accountStatus === "suspended",
        diseaseCode: r.diseaseCode, confidence: r.confidence, status: r.verificationStatus,
        imageUrl: r.imageId ? await ctx.storage.getUrl(r.imageId) : null,
        barangay: r.barangay, municipality: r.municipality,
        hasLocation: r.latitude !== undefined && r.longitude !== undefined,
        capturedAt: r.capturedAt, sharedAt: r._creationTime, modelVersion: r.modelVersion,
        verifiedBy: verifier ? nameOf(verifier) : null, verifiedAt: r.verifiedAt ?? null,
      };
    }));
  },
});

/** Per-user history used as an authenticity signal for posts and scans. */
async function authorHistory(ctx: QueryCtx, userId: Id<"users">) {
  const records = await ctx.db.query("diagnosisRecords").withIndex("by_user", (q) => q.eq("userId", userId)).collect();
  const posts = await ctx.db.query("communityPosts").withIndex("by_user", (q) => q.eq("userId", userId)).collect();
  return {
    scansShared: records.length,
    scansVerified: records.filter((r) => r.verificationStatus === "verified").length,
    scansRejected: records.filter((r) => r.verificationStatus === "rejected").length,
    posts: posts.length,
    postsRemoved: posts.filter((p) => p.moderationStatus !== "visible").length,
  };
}

/** Community posts with the signals an admin needs to judge authenticity. */
export const listPosts = query({
  args: { limit: v.optional(v.number()) },
  handler: async (ctx, { limit }) => {
    await requireAdmin(ctx);
    const posts = await ctx.db.query("communityPosts").order("desc").take(limit ?? 200);
    const history = new Map<string, Awaited<ReturnType<typeof authorHistory>>>();
    return await Promise.all(posts.map(async (p) => {
      const author = await ctx.db.get(p.userId);
      if (!history.has(p.userId)) history.set(p.userId, await authorHistory(ctx, p.userId));
      const linkedId = p.linkedDiagnosisRecordId ? ctx.db.normalizeId("diagnosisRecords", p.linkedDiagnosisRecordId) : null;
      const linked = linkedId ? await ctx.db.get(linkedId) : null;
      const comments = await ctx.db.query("comments").withIndex("by_post", (q) => q.eq("postId", p._id)).collect();
      return {
        postId: p._id, userId: p.userId, userName: nameOf(author), userSuspended: author?.accountStatus === "suspended",
        title: p.title, body: p.body, diseaseTag: p.diseaseTag,
        imageUrl: p.imageId ? await ctx.storage.getUrl(p.imageId) : null,
        barangay: p.barangay, municipality: p.municipality, createdAt: p._creationTime,
        verificationStatus: p.verificationStatus, moderationStatus: p.moderationStatus,
        upvotes: p.upvoteCount, comments: comments.length,
        linkedScan: linked ? {
          recordId: linked._id, diseaseCode: linked.diseaseCode, confidence: linked.confidence,
          status: linked.verificationStatus, imageUrl: linked.imageId ? await ctx.storage.getUrl(linked.imageId) : null,
          sameAuthor: linked.userId === p.userId,
        } : null,
        authorHistory: history.get(p.userId)!,
      };
    }));
  },
});

export const listComments = query({
  args: { limit: v.optional(v.number()) },
  handler: async (ctx, { limit }) => {
    await requireAdmin(ctx);
    const comments = await ctx.db.query("comments").order("desc").take(limit ?? 300);
    return await Promise.all(comments.map(async (c) => {
      const [author, post] = await Promise.all([ctx.db.get(c.userId), ctx.db.get(c.postId)]);
      return {
        commentId: c._id, userId: c.userId, userName: nameOf(author), body: c.body,
        postId: c.postId, postTitle: post?.title ?? "(deleted post)",
        moderationStatus: c.moderationStatus, createdAt: c._creationTime,
      };
    }));
  },
});

export const listUsers = query({
  args: {},
  handler: async (ctx) => {
    await requireAdmin(ctx);
    const users = await ctx.db.query("users").order("desc").collect();
    return await Promise.all(users.map(async (u) => ({
      userId: u._id, name: u.name ?? null, email: u.email ?? null,
      role: u.role ?? "farmer", accountStatus: u.accountStatus ?? "active",
      barangay: u.barangay ?? "", municipality: u.municipality ?? "", createdAt: u._creationTime,
      hasDevice: (await ctx.db.query("deviceTokens").withIndex("by_user", (q) => q.eq("userId", u._id)).collect())
        .some((d) => d.active),
      ...(await authorHistory(ctx, u._id)),
    })));
  },
});

/** Automatic alert log (newest first), with the current severity numbers for each disease. */
export const listOutbreaks = query({
  args: {
    status: v.optional(v.union(
      v.literal("scheduled"), v.literal("sent"), v.literal("dismissed"), v.literal("pending"), v.literal("approved"),
    )),
  },
  handler: async (ctx, { status }) => {
    await requireAdmin(ctx);
    const rows = status
      ? await ctx.db.query("outbreaks").withIndex("by_status", (q) => q.eq("status", status)).order("desc").take(200)
      : await ctx.db.query("outbreaks").order("desc").take(200);
    return await Promise.all(rows.map(async (o) => {
      const severity = [];
      for (const code of o.diseaseCodes) {
        const s = await ctx.db.query("barangayDiseaseStats").withIndex("by_area_disease", (q) =>
          q.eq("barangay", o.barangay).eq("municipality", o.municipality).eq("diseaseCode", code)).unique();
        // A row left with no reports in the window (all deleted or rejected) has no level, not "mild".
        severity.push({ diseaseCode: code, tier: s && s.rawReportCount > 0 ? s.severityTier : null, farms: s?.distinctFarms ?? 0,
          reports: s?.rawReportCount ?? 0, score: s?.weightedScore ?? 0,
          baselineFarms: s?.baselineFarms ?? null, lastWeekFarms: s?.lastWeekFarms ?? null,
          monitoringStatus: s?.monitoringStatus ?? null, severeAt: s?.severeAt ?? null });
      }
      const reviewer = o.reviewedBy ? await ctx.db.get(o.reviewedBy) : null;
      return {
        outbreakId: o._id, barangay: o.barangay, municipality: o.municipality, diseaseCodes: o.diseaseCodes,
        level: o.level ?? "severe",
        // Old admin-approved rows read as sent; leftover "pending" ones never went out.
        status: o.status === "approved" ? "sent" : o.status,
        source: o.source, declaredAt: o.declaredAt, message: o.message ?? null,
        reviewedBy: reviewer ? nameOf(reviewer) : null, reviewedAt: o.reviewedAt ?? null, note: o.note ?? null,
        recipientsNotified: o.recipientsNotified ?? null,
        trigger: o.trigger ?? null,
        severity,
      };
    }));
  },
});

const outbreakId = v.string();

/**
 * Mark an alert as a false alarm. If it is still "scheduled" (the first minute) it is cancelled and
 * nobody is notified; if it was already sent, this records the review (farmers are not messaged
 * again). Either way the cooldown keeps the same level from re-alerting for 14 days.
 */
export const dismissOutbreak = mutation({
  args: { outbreakId, note: v.optional(v.string()) },
  handler: async (ctx, { outbreakId, note }) => {
    const admin = await requireAdmin(ctx);
    const id = ctx.db.normalizeId("outbreaks", outbreakId);
    const o = id ? await ctx.db.get(id) : null;
    if (!id || !o) throw new ConvexError("Outbreak not found.");
    if (o.status === "dismissed") throw new ConvexError("This alert was already dismissed.");
    await ctx.db.patch(id, { status: "dismissed", reviewedBy: admin._id, reviewedAt: Date.now(), note });
  },
});

export const recentNotifications = query({
  args: { limit: v.optional(v.number()) },
  handler: async (ctx, { limit }) => {
    await requireAdmin(ctx);
    const rows = await ctx.db.query("notifications").order("desc").take(limit ?? 50);
    return rows.map((n) => ({
      notificationId: n._id,
      type: n.type,
      recipientUserId: n.recipientUserId ?? null,
      areaScope: n.areaScope ?? null,
      title: n.title,
      deliveryStatus: n.deliveryStatus,
      createdAt: n._creationTime,
    }));
  },
});

/**
 * Reported posts/comments, one row per item, most-reported first (then most recently reported).
 * "open" = awaiting review; "resolved" = dismissed or actioned (latest 200 reports).
 */
export const listReports = query({
  args: { status: v.optional(v.union(v.literal("open"), v.literal("resolved"))) },
  handler: async (ctx, { status }) => {
    await requireAdmin(ctx);
    const rows = status === "resolved"
      ? (await ctx.db.query("reports").order("desc").take(400)).filter((r) => r.status !== "open").slice(0, 200)
      : await ctx.db.query("reports").withIndex("by_status", (q) => q.eq("status", "open")).collect();

    const groups = new Map<string, Doc<"reports">[]>();
    rows.forEach((r) => {
      const key = `${r.targetType}:${r.targetId}`;
      groups.set(key, [...(groups.get(key) ?? []), r]);
    });

    const items = await Promise.all([...groups.values()].map(async (reports) => {
      const { targetType, targetId, postId } = reports[0];
      const post = await ctx.db.get(postId);
      const comment = targetType === "comment"
        ? await ctx.db.get(targetId as Id<"comments">)
        : null;
      const authorId = targetType === "post" ? post?.userId : comment?.userId;
      const author = authorId ? await ctx.db.get(authorId) : null;
      const reasonCounts: Record<string, number> = {};
      reports.forEach((r) => { reasonCounts[r.reason] = (reasonCounts[r.reason] ?? 0) + 1; });
      const times = reports.map((r) => r._creationTime);
      const latestResolved = reports.reduce<Doc<"reports"> | null>(
        (acc, r) => (r.resolvedAt && (!acc || r.resolvedAt > (acc.resolvedAt ?? 0)) ? r : acc), null);
      return {
        targetType,
        targetId,
        postId,
        postTitle: post?.title ?? "(deleted post)",
        text: targetType === "post" ? (post?.body ?? "") : (comment?.body ?? "(deleted comment)"),
        imageUrl: targetType === "post" && post?.imageId ? await ctx.storage.getUrl(post.imageId) : null,
        authorName: nameOf(author),
        moderationStatus: (targetType === "post" ? post?.moderationStatus : comment?.moderationStatus) ?? "removed",
        reporterCount: reports.length,
        reasonCounts,
        notes: reports.flatMap((r) => (r.note ? [r.note] : [])),
        firstReportedAt: Math.min(...times),
        lastReportedAt: Math.max(...times),
        outcome: latestResolved?.status ?? null,
        resolvedAt: latestResolved?.resolvedAt ?? null,
      };
    }));
    return items.sort((a, b) =>
      status === "resolved"
        ? (b.resolvedAt ?? 0) - (a.resolvedAt ?? 0)
        : b.reporterCount - a.reporterCount || b.lastReportedAt - a.lastReportedAt);
  },
});

/** Closes an item's open reports: dismissed (no action), or actioned with an optional hide/remove. */
export const resolveReports = mutation({
  args: {
    targetType: reportTargetType,
    targetId: v.string(),
    outcome: v.union(v.literal("dismissed"), v.literal("actioned")),
    moderation: v.optional(v.union(v.literal("hidden"), v.literal("removed"))),
  },
  handler: async (ctx, { targetType, targetId, outcome, moderation }) => {
    const admin = await requireAdmin(ctx);
    if (moderation) {
      const id = targetType === "post"
        ? ctx.db.normalizeId("communityPosts", targetId)
        : ctx.db.normalizeId("comments", targetId);
      if (!id || !(await ctx.db.get(id))) throw new ConvexError("Content not found.");
      await ctx.db.patch(id, { moderationStatus: moderation });
    }
    await resolveOpenReports(ctx, targetType, targetId, moderation ? "actioned" : outcome, admin._id);
  },
});
