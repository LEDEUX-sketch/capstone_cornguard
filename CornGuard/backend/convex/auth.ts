import { Password } from "@convex-dev/auth/providers/Password";
import { convexAuth } from "@convex-dev/auth/server";
import { ConvexError } from "convex/values";
import { EmailOtp, PasswordResetOtp, TEST_DOMAINS } from "./emailOtp";

/**
 * Email/password accounts with email verification. The Android app calls the `auth:signIn` action
 * directly with `{ provider: "password", params: { email, password, flow: "signUp" | "signIn" } }`.
 *
 * - A new account (signUp), or an account whose email isn't verified yet (signIn), gets a 6-digit
 *   code by email (emailOtp.ts) and the call returns `{ tokens: null }` instead of a session.
 * - The app then calls `signIn` with `{ email, code, flow: "email-verification" }` and gets back
 *   `{ tokens: { token, refreshToken } }`; it refreshes by calling `signIn` with `{ refreshToken }`.
 *
 * Forgot password: `{ email, flow: "reset" }` emails a code (emailOtp.ts PasswordResetOtp; an unknown
 * email throws), then `{ email, code, newPassword, flow: "reset-verification" }` sets the new password
 * (8+ characters, same rule as sign-up), ends the account's other sessions and returns `{ tokens }`.
 *
 * Accounts that existed before verification was added were marked verified once
 * (authMigrations:markExistingVerified). Profile fields are written afterwards by `users:createProfile`.
 */
export const { auth, signIn, signOut, store, isAuthenticated } = convexAuth({
  providers: [
    Password({
      verify: EmailOtp,
      reset: PasswordResetOtp,
      profile(params) {
        const email = String(params.email ?? "").trim().toLowerCase();
        if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) throw new ConvexError("Enter a valid email address.");
        // Demo / test domains can't receive a code: refused for new accounts unless the deployment
        // allows them (dev: AUTH_ALLOW_TEST_DOMAINS=1). Existing demo accounts are already verified.
        const domain = email.split("@")[1];
        if (params.flow === "signUp" && TEST_DOMAINS.includes(domain) && process.env.AUTH_ALLOW_TEST_DOMAINS !== "1") {
          throw new ConvexError("Use your own email address: a code will be sent to it.");
        }
        return { email };
      },
    }),
  ],
});
