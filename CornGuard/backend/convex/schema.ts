import { authTables } from "@convex-dev/auth/server";
import { defineSchema, defineTable } from "convex/server";
import { v } from "convex/values";

/**
 * CornGuard data model — the Convex equivalent of the former Firestore collections
 * (users, farms, diagnosisRecordsCloud, communityPosts + comments/votes subcollections,
 * deviceTokens, notifications, diseaseReferenceCloud). Every row carries Convex's
 * `_creationTime` (epoch ms), which replaces Firestore's `created_at`.
 */
export const moderationStatus = v.union(
  v.literal("visible"),
  v.literal("hidden"),
  v.literal("removed"),
);
export const outbreakStatus = v.union(
  v.literal("pending"), v.literal("confirmed"), v.literal("rejected"), v.literal("expired"),
);
export const reportTargetType = v.union(v.literal("post"), v.literal("comment"));

/** Treatment guide review tier; KEEP IN SYNC with the app's model/ReviewStatus.kt stored values. */
export const guideReviewStatus = v.union(
  v.literal("unreviewed"),
  v.literal("sources_reviewed"),
  v.literal("expert_verified"),
);
// KEEP IN SYNC with the app's ReportReason and admin-web's REPORT_REASON_LABEL.
export const reportReason = v.union(
  v.literal("wrong_info"),
  v.literal("spam"),
  v.literal("offensive"),
  v.literal("off_topic"),
  v.literal("other"),
);
export const verificationStatus = v.union(
  v.literal("unverified"),
  v.literal("verified"),
  v.literal("rejected"),
);
export const areaField = v.union(
  v.literal("barangay"),
  v.literal("municipality"),
  v.literal("province"),
);

export default defineSchema({
  ...authTables,

  // Extends Convex Auth's users table (same base fields + indexes) with the CornGuard profile.
  // A user without `name` has signed up but not yet created their profile.
  users: defineTable({
    name: v.optional(v.string()),
    image: v.optional(v.string()),
    email: v.optional(v.string()),
    emailVerificationTime: v.optional(v.number()),
    phone: v.optional(v.string()),
    phoneVerificationTime: v.optional(v.number()),
    isAnonymous: v.optional(v.boolean()),

    role: v.optional(v.union(v.literal("farmer"), v.literal("admin"))),
    accountStatus: v.optional(v.union(v.literal("active"), v.literal("suspended"))),
    barangay: v.optional(v.string()),
    municipality: v.optional(v.string()),
    province: v.optional(v.string()),
    mobileNumber: v.optional(v.string()),
    // "fresh" from registration until the app's first-sign-in tutorial is finished or skipped.
    // Missing = an account from before the tutorial existed: treated as "done".
    onboardingStatus: v.optional(v.union(v.literal("fresh"), v.literal("done"))),
  })
    .index("email", ["email"])
    .index("phone", ["phone"]),

  farms: defineTable({
    ownerId: v.id("users"),
    name: v.string(),
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
    latitude: v.optional(v.number()),
    longitude: v.optional(v.number()),
    // The edge the farmer walked with GPS in the app (Start/Stop). Older pin-only farms have none.
    boundary: v.optional(v.array(v.object({ lat: v.number(), lng: v.number() }))),
    areaSqM: v.optional(v.number()),
    /** When the boundary was walked (epoch ms, phone clock); it may reach the server much later. */
    recordedAt: v.optional(v.number()),
    /** The app's own id for the farm, so a retried offline upload never saves it twice. */
    clientId: v.optional(v.string()),
  })
    .index("by_owner", ["ownerId"])
    .index("by_owner_and_clientId", ["ownerId", "clientId"]),

  // Opt-in cloud copies of on-device scans.
  diagnosisRecords: defineTable({
    userId: v.id("users"),
    localId: v.string(),
    farmId: v.optional(v.id("farms")),
    diseaseCode: v.string(),
    confidence: v.number(),
    imageId: v.optional(v.id("_storage")),
    capturedAt: v.number(),
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
    latitude: v.optional(v.number()),
    longitude: v.optional(v.number()),
    modelVersion: v.string(),
    verificationStatus,
    verifiedBy: v.optional(v.id("users")),
    verifiedAt: v.optional(v.number()),
    source: v.string(),
    /**
     * Taken more than 100 m from every farm the farmer recorded (the app checks it by GPS). Kept as
     * the farmer's record only: never verified, so never on the Outbreak Map, heatmap or alerts, and
     * never linked to a Community post. Its barangay is where the photo was taken (may be empty).
     */
    outsideFarm: v.optional(v.boolean()),
  })
    .index("by_user", ["userId"])
    .index("by_user_local", ["userId", "localId"])
    .index("by_status", ["verificationStatus"])
    .index("by_area_disease_status_time", [
      "barangay",
      "municipality",
      "diseaseCode",
      "verificationStatus",
      "capturedAt",
    ]),

  // Outbreak severity per barangay + disease over a rolling window (barangayStats.ts), ported
  // from caps 3. Keyed by barangay AND municipality: barangay names repeat across towns.
  barangayDiseaseStats: defineTable({
    barangay: v.string(),
    municipality: v.string(),
    diseaseCode: v.string(),
    windowStart: v.number(),
    windowEnd: v.number(),
    weightedScore: v.number(),
    distinctFarms: v.number(),
    distinctFarmers: v.optional(v.number()), // different accounts behind those farms (one farmer can't raise a level)
    rawReportCount: v.number(),
    // Old rule (usual farms per 14 days); no longer written.
    usualFarms: v.optional(v.number()),
    // Baseline monitoring (lib/outbreakRules); optional for rows written before it existed.
    // "collecting" = not enough data yet (outbreak status Undetermined, no alerts).
    monitoringStatus: v.optional(v.union(v.literal("collecting"), v.literal("provisional"), v.literal("established"))),
    baselineFarms: v.optional(v.number()),   // usual farms reporting this disease per week
    excludedWeeks: v.optional(v.number()),   // outbreak weeks left out of that baseline
    // "neighbours" = borrowed from the barangay + its bordering barangays (not enough data of its own);
    // neighbourAreas = how many of them had data.
    baselineSource: v.optional(v.union(v.literal("own"), v.literal("neighbours"))),
    neighbourAreas: v.optional(v.number()),
    lastWeekFarms: v.optional(v.number()),   // farms in the 7 days before the current 7 (trend)
    dataWeeks: v.optional(v.number()),       // baseline weeks in which the barangay shared any scan
    historyScans: v.optional(v.number()),    // verified scans of any kind in those weeks (warm-up)
    // This disease's own verified scans in the baseline weeks, and their distinct farmers (accounts)
    // and farms (lib/outbreakRules.farmUnit) — shown in the admin Baselines panel.
    baselineScans: v.optional(v.number()),
    baselineFarmers: v.optional(v.number()),
    baselineFarmsCovered: v.optional(v.number()),
    monitoringSince: v.optional(v.number()), // the barangay's first verified scan
    // Farm cut-offs from the baseline (lib/outbreakRules.classifyOutbreak).
    moderateAt: v.optional(v.number()),
    severeAt: v.optional(v.number()),
    // Outbreak level in the area (not how badly a leaf is affected).
    severityTier: v.union(v.literal("mild"), v.literal("moderate"), v.literal("severe")),
    isActiveOutbreak: v.boolean(),
    outbreakDeclaredAt: v.optional(v.number()),
    lastUpdated: v.number(),
  }).index("by_area_disease", ["barangay", "municipality", "diseaseCode"]),

  // Automatic disease-level alerts (outbreakAlerts.ts). A barangay + disease rising to moderate or
  // severe creates a "scheduled" row, sent a minute later ("sent") to farmers in that barangay and the
  // bordering ones; diseases crossing the same level there within that minute share one alert.
  // "pending" / "approved" are rows from the old admin-approval flow (and "approved" = CLI test alerts).
  outbreaks: defineTable({
    barangay: v.string(),
    municipality: v.string(),
    // One disease per outbreak (admin validation reviews one barangay + disease at a time).
    diseaseCode: v.string(),
    /** Always [diseaseCode]; kept for the notification code and older readers. */
    diseaseCodes: v.array(v.string()),
    level: v.union(v.literal("moderate"), v.literal("severe")),
    // Admin validation (lib/outbreakValidation.ts): a detected rise is "pending" until an admin
    // confirms or rejects it; "expired" = the level dropped back before anyone reviewed it.
    status: outbreakStatus,
    // "manual" = a CLI test alert (devAccounts.sendTestAlert); admins can no longer raise alerts by hand.
    source: v.union(v.literal("automatic"), v.literal("manual")),
    declaredAt: v.number(),
    message: v.optional(v.string()),   // custom text (test alerts)
    // Audit trail of the admin decision: who, when, remarks (required reason when rejected).
    reviewedBy: v.optional(v.id("users")),
    reviewedAt: v.optional(v.number()),
    note: v.optional(v.string()),
    confirmedAt: v.optional(v.number()),
    /** Farms in the area when the admin decided (a rejection reopens only with more farms). */
    farmsAtReview: v.optional(v.number()),
    /** When farmers were notified; set once, so a confirmed outbreak is never announced twice. */
    announcedAt: v.optional(v.number()),
    recipientsNotified: v.optional(v.number()),
    // Why it fired, per disease, as of the moment it fired (missing on older rows and test alerts).
    trigger: v.optional(v.array(v.object({
      diseaseCode: v.string(),
      farms: v.number(),
      baselineFarms: v.number(),
      threshold: v.number(),
      monitoringStatus: v.string(),
      baselineSource: v.optional(v.string()),
      farmers: v.optional(v.number()),
    }))),
  })
    .index("by_status", ["status"])
    .index("by_area_status", ["barangay", "municipality", "status"])
    .index("by_area_disease", ["barangay", "municipality", "diseaseCode"]),

  communityPosts: defineTable({
    userId: v.id("users"),
    linkedDiagnosisRecordId: v.optional(v.string()),
    title: v.string(),
    body: v.string(),
    diseaseTag: v.string(),
    imageId: v.optional(v.id("_storage")),
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
    verificationStatus,
    verifiedBy: v.optional(v.id("users")),
    verifiedAt: v.optional(v.number()),
    moderationStatus,
    upvoteCount: v.number(),
  })
    .index("by_moderation", ["moderationStatus"])
    .index("by_moderation_barangay", ["moderationStatus", "barangay"])
    .index("by_moderation_municipality", ["moderationStatus", "municipality"])
    .index("by_moderation_province", ["moderationStatus", "province"])
    .index("by_user", ["userId"]),

  comments: defineTable({
    postId: v.id("communityPosts"),
    userId: v.id("users"),
    body: v.string(),
    moderationStatus,
  }).index("by_post", ["postId"]),

  // A farmer flagging a post or comment for admin review. Reports never hide anything for other
  // users; they only rank the admin queue (admin.listReports). The reporter stops seeing the item.
  reports: defineTable({
    targetType: reportTargetType,
    targetId: v.string(),
    /** The post itself, or the comment's post. */
    postId: v.id("communityPosts"),
    reporterId: v.id("users"),
    reason: reportReason,
    note: v.optional(v.string()),
    status: v.union(v.literal("open"), v.literal("dismissed"), v.literal("actioned")),
    resolvedBy: v.optional(v.id("users")),
    resolvedAt: v.optional(v.number()),
  })
    .index("by_target_reporter", ["targetType", "targetId", "reporterId"])
    .index("by_reporter", ["reporterId"])
    .index("by_status", ["status"])
    .index("by_target_status", ["targetType", "targetId", "status"])
    .index("by_post", ["postId"]),

  postVotes: defineTable({
    postId: v.id("communityPosts"),
    userId: v.id("users"),
  })
    .index("by_post", ["postId"])
    .index("by_post_user", ["postId", "userId"]),

  deviceTokens: defineTable({
    userId: v.id("users"),
    deviceId: v.string(),
    fcmToken: v.string(),
    active: v.boolean(),
  })
    .index("by_user", ["userId"])
    .index("by_user_device", ["userId", "deviceId"]),

  // Written only by server code; delivered by push.sendNotification.
  notifications: defineTable({
    recipientUserId: v.optional(v.id("users")),
    areaScope: v.optional(v.string()),
    type: v.string(),
    title: v.string(),
    message: v.string(),
    relatedPostId: v.optional(v.string()),
    relatedRecordId: v.optional(v.string()),
    diseaseCode: v.optional(v.string()),
    deliveryStatus: v.union(v.literal("pending"), v.literal("sent"), v.literal("failed")),
    readAt: v.optional(v.number()),
  }).index("by_recipient", ["recipientUserId"]),

  // Append-only audit trail of verification status changes (lib/verificationLog.ts). Never patched
  // or deleted, even when its scan or post is removed. D-02 asks for this history so a technician
  // role, if approved, can be added without a destructive migration.
  verificationEvents: defineTable({
    targetType: v.union(v.literal("diagnosisRecord"), v.literal("communityPost")),
    targetId: v.string(),
    // Missing on the first event (the status the item was created with).
    fromStatus: v.optional(verificationStatus),
    toStatus: verificationStatus,
    // "shared" / "posted" = created unverified, "auto_verified" = the share rule verified it,
    // "admin_review" = an admin verified or rejected it.
    reason: v.union(
      v.literal("shared"), v.literal("posted"), v.literal("auto_verified"), v.literal("admin_review"),
    ),
    // Missing = automatic (no person acted).
    actorId: v.optional(v.id("users")),
    at: v.number(),
  }).index("by_target", ["targetType", "targetId"]),

  // Treatment guides, one per class the model can detect, managed in the admin website
  // (diseaseReferences.ts). The app syncs them into its Room cache and reads that offline.
  diseaseReferences: defineTable({
    diseaseCode: v.string(),
    displayName: v.string(),
    symptoms: v.string(),
    treatmentSteps: v.string(),
    preventionSteps: v.string(),
    causes: v.string(),
    duration: v.string(),
    sourceReference: v.string(),
    contentVersion: v.string(),
    /** Last change (epoch ms); the app shows it as the guide's updatedAt. */
    publishedAt: v.number(),
    /** How far the content has been checked; KEEP IN SYNC with the app's model/ReviewStatus.kt. */
    reviewStatus: guideReviewStatus,
    reviewedBy: v.string(),
    /** Epoch ms; 0 = never reviewed. */
    reviewedAt: v.number(),
    updatedBy: v.optional(v.id("users")),
  }).index("by_code", ["diseaseCode"]),

  // D-13 demonstration farm areas: MADE-UP polygons on real farmland, 3-5 per Bukidnon barangay,
  // generated by gis/demo-farm-areas/ and loaded with `npx convex import` (backend/README.md).
  // Never linked to a user and never read by outbreak counting, baselines or alerts.
  demoFarmAreas: defineTable({
    areaId: v.string(), // `{barangay PSGC}-{nn}`
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
    kind: v.literal("simulated"),
    version: v.string(),
    areaHa: v.number(),
    cropPct: v.number(),
    // A point inside the polygon (WGS84), used for impact-zone distances.
    centerLat: v.number(),
    centerLng: v.number(),
    // GeoJSON Polygon coordinates: rings of [lng, lat].
    coordinates: v.array(v.array(v.array(v.number()))),
    // Sample shared reports for the farm card (demo data, at most 2 per area).
    reports: v.array(v.object({
      diseaseCode: v.string(),
      count: v.number(),
      confidence: v.number(),
      daysAgo: v.number(),
      verifiedBy: v.union(v.literal("auto"), v.literal("admin")),
      // The level shown when the barangay has no real level for the disease; "past" = older than 7 days.
      sampleLevel: v.union(
        v.literal("mild"), v.literal("moderate"), v.literal("severe"), v.literal("review"), v.literal("past"),
      ),
    })),
  })
    .index("by_areaId", ["areaId"])
    .index("by_barangay_and_municipality", ["barangay", "municipality"]),

  // Dev only (AUTH_DEV_CODES=1): sign-up codes for the test domains, stored instead of emailed so
  // scripts can finish verification (emailOtp.ts, devAccounts:latestAuthCode). Empty on prod.
  devAuthCodes: defineTable({
    email: v.string(),
    code: v.string(),
    at: v.number(),
  }).index("by_email_and_at", ["email", "at"]),
});
