import { v } from "convex/values";
import { query } from "./_generated/server";
import { currentUserId } from "./lib/access";
import schema from "./schema";

/**
 * D-13 demonstration farm areas (simulated, not real farms). Loaded with `npx convex import`
 * from gis/demo-farm-areas/out/demo-farm-areas.convex.jsonl; read-only here. Outbreak counting,
 * baselines and alerts never read this table.
 */

/** Upper bound on rows returned; the generator writes about 1,700 for Bukidnon. */
export const MAX_DEMO_FARM_AREAS = 5000;

const areaValidator = schema.tables.demoFarmAreas.validator.omit("province", "version");

/** Every demo area, for the admin and app maps. Signed-out callers get an empty list. */
export const list = query({
  args: {},
  returns: v.array(areaValidator.extend({ _id: v.id("demoFarmAreas") })),
  handler: async (ctx) => {
    if (!(await currentUserId(ctx))) return [];
    const rows = await ctx.db.query("demoFarmAreas").take(MAX_DEMO_FARM_AREAS);
    return rows.map(({ _creationTime, province, version, ...rest }) => rest);
  },
});
