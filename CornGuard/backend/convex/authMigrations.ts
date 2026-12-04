import { v } from "convex/values";
import { internalMutation } from "./_generated/server";

/**
 * One-off: marks every email/password account that existed before email verification as verified,
 * so it keeps signing in without a code (demo and admin accounts can't receive mail). New accounts
 * are verified by the emailed code. Safe to run again. CLI only:
 *
 *   npx convex run authMigrations:markExistingVerified
 */
export const markExistingVerified = internalMutation({
  args: {},
  returns: v.object({ accounts: v.number(), alreadyVerified: v.number() }),
  handler: async (ctx) => {
    let accounts = 0;
    let alreadyVerified = 0;
    const now = Date.now();
    for await (const account of ctx.db.query("authAccounts")) {
      if (account.provider !== "password") continue;
      if (account.emailVerified) { alreadyVerified++; continue; }
      await ctx.db.patch(account._id, { emailVerified: account.providerAccountId });
      const user = await ctx.db.get(account.userId);
      if (user && !user.emailVerificationTime) await ctx.db.patch(user._id, { emailVerificationTime: now });
      accounts++;
    }
    return { accounts, alreadyVerified };
  },
});
