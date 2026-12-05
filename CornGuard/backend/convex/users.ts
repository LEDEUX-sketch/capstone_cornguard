import { ConvexError, v } from "convex/values";
import { Doc, Id } from "./_generated/dataModel";
import { mutation, query, QueryCtx } from "./_generated/server";
import { currentUserId, requireActiveUser, requireUser } from "./lib/access";

/** Most farms one farmer can save (My Farms). */
// Per account. Farms are outbreak units (lib/outbreakRules.farmUnit), so keep it to a realistic number.
const MAX_FARMS = 5;

/** Shape returned to the app for `AuthUser` / `UserProfile`. */
async function toProfile(ctx: QueryCtx, user: Doc<"users">) {
  const farms = await ctx.db
    .query("farms")
    .withIndex("by_owner", (q) => q.eq("ownerId", user._id))
    .collect();
  return {
    userId: user._id,
    email: user.email ?? null,
    displayName: user.name ?? null,
    mobileNumber: user.mobileNumber ?? null,
    barangay: user.barangay ?? "",
    municipality: user.municipality ?? "",
    province: user.province ?? "",
    role: user.role ?? "farmer",
    accountStatus: user.accountStatus ?? "active",
    onboardingStatus: user.onboardingStatus ?? "done",
    farmIds: farms.map((f) => f._id as string),
  };
}

/** The signed-in user, or null. Also used by the app to learn its own user id after sign-in. */
export const viewer = query({
  args: {},
  handler: async (ctx) => {
    const userId = await currentUserId(ctx);
    if (!userId) return null;
    const user = await ctx.db.get(userId);
    return user ? await toProfile(ctx, user) : null;
  },
});

export const get = query({
  args: { userId: v.string() },
  handler: async (ctx, { userId }) => {
    if (!(await currentUserId(ctx))) return null;
    const id = ctx.db.normalizeId("users", userId);
    const user = id ? await ctx.db.get(id) : null;
    // A signed-up user without a display name has no profile yet (same as a missing Firestore doc).
    if (!user || user.name === undefined) return null;
    return await toProfile(ctx, user);
  },
});

/** Second step of registration. Role and account status are always set server-side. */
export const createProfile = mutation({
  args: {
    displayName: v.string(),
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
  },
  handler: async (ctx, args) => {
    const user = await requireActiveUser(ctx);
    // A brand-new account (no profile yet) is "Fresh": the app shows it the onboarding tutorial.
    const isNewAccount = user.name === undefined && user.onboardingStatus === undefined;
    await ctx.db.patch(user._id, {
      ...(isNewAccount ? { onboardingStatus: "fresh" as const } : {}),
      name: args.displayName,
      barangay: args.barangay,
      municipality: args.municipality,
      province: args.province,
      role: user.role ?? "farmer",
      accountStatus: user.accountStatus ?? "active",
    });
  },
});

/** Only these profile fields are user-editable (role / accountStatus are admin-only). */
export const update = mutation({
  args: {
    displayName: v.optional(v.string()),
    barangay: v.optional(v.string()),
    municipality: v.optional(v.string()),
    province: v.optional(v.string()),
    mobileNumber: v.optional(v.string()),
  },
  handler: async (ctx, args) => {
    const user = await requireActiveUser(ctx);
    const patch: Partial<Doc<"users">> = {};
    if (args.displayName !== undefined) patch.name = args.displayName;
    if (args.barangay !== undefined) patch.barangay = args.barangay;
    if (args.municipality !== undefined) patch.municipality = args.municipality;
    if (args.province !== undefined) patch.province = args.province;
    if (args.mobileNumber !== undefined) patch.mobileNumber = args.mobileNumber;
    await ctx.db.patch(user._id, patch);
  },
});

/**
 * Saves a farm (My Farms): the edge the farmer walked with GPS in the app (Start/Stop), plus the
 * area its middle falls in. Anywhere: inside Bukidnon the app sends the official barangay names
 * from the bundled boundaries; elsewhere the names come from an online lookup the farmer can edit. `latitude`/`longitude` are that middle point. Farms are private: only their
 * owner can list them, and a farm's location leaves the owner only with a scan they share.
 *
 * Boundaries are recorded offline and uploaded later, so the call is idempotent on `clientId`: a
 * retry after a dropped connection returns the farm saved the first time.
 */
export const createFarm = mutation({
  args: {
    name: v.string(),
    barangay: v.string(),
    municipality: v.string(),
    province: v.string(),
    latitude: v.number(),
    longitude: v.number(),
    clientId: v.optional(v.string()),
    boundary: v.optional(v.array(v.object({ lat: v.number(), lng: v.number() }))),
    areaSqM: v.optional(v.number()),
    recordedAt: v.optional(v.number()),
  },
  handler: async (ctx, args) => {
    const user = await requireActiveUser(ctx);
    if (args.clientId !== undefined) {
      const saved = await ctx.db
        .query("farms")
        .withIndex("by_owner_and_clientId", (q) => q.eq("ownerId", user._id).eq("clientId", args.clientId))
        .first();
      if (saved) return saved._id;
    }
    const name = args.name.trim();
    if (name.length < 1 || name.length > 40) throw new ConvexError("Give the farm a name (up to 40 characters).");
    const barangay = args.barangay.trim();
    const municipality = args.municipality.trim();
    const province = args.province.trim();
    if (!barangay || !municipality || !province) {
      throw new ConvexError("Fill in the farm's barangay, municipality and province.");
    }
    if (!Number.isFinite(args.latitude) || !Number.isFinite(args.longitude) ||
        Math.abs(args.latitude) > 90 || Math.abs(args.longitude) > 180) {
      throw new ConvexError("The farm's location is not valid.");
    }
    if (args.boundary !== undefined) validateBoundary(args.boundary, args.areaSqM);
    const existing = await ctx.db.query("farms").withIndex("by_owner", (q) => q.eq("ownerId", user._id)).take(MAX_FARMS);
    if (existing.length >= MAX_FARMS) throw new ConvexError(`You can save up to ${MAX_FARMS} farms.`);
    return await ctx.db.insert("farms", { ownerId: user._id, ...args, name, barangay, municipality, province });
  },
});

/** Most GPS points kept per boundary; the app thins a long walk down to this. KEEP IN SYNC with FarmGeometry.MAX_POINTS. */
const MAX_BOUNDARY_POINTS = 1000;
/** Largest farm accepted (500 ha) — anything bigger is a recording mistake. */
const MAX_FARM_AREA_SQM = 5_000_000;

function validateBoundary(boundary: { lat: number; lng: number }[], areaSqM: number | undefined) {
  if (boundary.length < 3 || boundary.length > MAX_BOUNDARY_POINTS) {
    throw new ConvexError("The farm boundary needs between 3 and 1000 GPS points.");
  }
  for (const p of boundary) {
    if (!Number.isFinite(p.lat) || !Number.isFinite(p.lng) || Math.abs(p.lat) > 90 || Math.abs(p.lng) > 180) {
      throw new ConvexError("The farm boundary has an invalid GPS point.");
    }
  }
  if (areaSqM !== undefined && (!Number.isFinite(areaSqM) || areaSqM <= 0 || areaSqM > MAX_FARM_AREA_SQM)) {
    throw new ConvexError("The farm boundary's area is not valid.");
  }
}

/** Removes one of the caller's farms. Scans already shared from it keep their location. */
export const deleteFarm = mutation({
  args: { farmId: v.string() },
  handler: async (ctx, { farmId }) => {
    const user = await requireUser(ctx);
    const id = ctx.db.normalizeId("farms", farmId);
    const farm = id ? await ctx.db.get(id) : null;
    if (!farm || farm.ownerId !== user._id) throw new ConvexError("That farm isn't yours.");
    await ctx.db.delete(farm._id);
  },
});

/**
 * The caller's own farms. Farm locations are private: asking for another user's farms returns [].
 * Not signed in is an error, not []: the app treats a farm missing from this list as removed on
 * another phone and deletes it, so a call made before the sign-in token is attached (app start)
 * must fail and be retried instead of wiping the phone's farms.
 */
export const farmsForUser = query({
  args: { userId: v.string() },
  handler: async (ctx, { userId }) => {
    const me = await currentUserId(ctx);
    if (!me) throw new ConvexError("You must be signed in.");
    if (me !== userId) return [];
    const farms = await ctx.db
      .query("farms")
      .withIndex("by_owner", (q) => q.eq("ownerId", me as Id<"users">))
      .collect();
    return farms.map((f) => ({
      farmId: f._id,
      ownerUserId: f.ownerId,
      name: f.name,
      barangay: f.barangay,
      municipality: f.municipality,
      province: f.province,
      latitude: f.latitude ?? null,
      longitude: f.longitude ?? null,
      boundary: f.boundary ?? null,
      areaSqM: f.areaSqM ?? null,
      recordedAt: f.recordedAt ?? null,
      clientId: f.clientId ?? null,
    }));
  },
});

/** The app's first-sign-in tutorial was finished or skipped; it won't be shown again. */
export const completeOnboarding = mutation({
  args: {},
  handler: async (ctx) => {
    const user = await requireUser(ctx);
    if (user.onboardingStatus !== "done") await ctx.db.patch(user._id, { onboardingStatus: "done" });
  },
});
