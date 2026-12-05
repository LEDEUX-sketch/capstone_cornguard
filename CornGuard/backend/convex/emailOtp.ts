import { Email } from "@convex-dev/auth/providers/Email";
import type { GenericActionCtx } from "convex/server";
import { internal } from "./_generated/api";
import type { DataModel } from "./_generated/dataModel";

/** How long a code stays valid. */
export const CODE_MINUTES = 15;

/** Addresses the team controls for demo and test accounts; they can't receive mail. */
export const TEST_DOMAINS = ["cornguard.app", "test.dev"];

/**
 * Email verification for the Password provider (auth.ts): a 6-digit code, sent by the team Gmail
 * (sendEmail.ts), valid for 15 minutes and usable once. Convex Auth also checks that the code is
 * entered for the same email it was sent to, and rate-limits failed attempts per account.
 *
 * Dev only: with AUTH_DEV_CODES=1, codes for the test domains are stored (devAuthCodes) instead of
 * emailed, so the smoke test and scripts can finish sign-up (devAccounts:latestAuthCode).
 */
export const EmailOtp = Email({
  id: "email-otp",
  maxAge: CODE_MINUTES * 60,
  generateVerificationToken: sixDigits,
  // Convex Auth passes the action ctx as a second argument; its Email typing (from Auth.js) omits it.
  sendVerificationRequest: ((params: CodeParams, ctx: GenericActionCtx<DataModel>) =>
    sendCode(params, ctx, "verify")) as unknown as (params: CodeParams) => Promise<void>,
});

/**
 * Forgot password: the same kind of 6-digit code, emailed with reset wording. The app sends
 * `{ email, flow: "reset" }` to get it, then `{ email, code, newPassword, flow: "reset-verification" }`,
 * which changes the password, signs out the account's other sessions and returns a new session.
 */
export const PasswordResetOtp = Email({
  id: "password-reset-otp",
  maxAge: CODE_MINUTES * 60,
  generateVerificationToken: sixDigits,
  sendVerificationRequest: ((params: CodeParams, ctx: GenericActionCtx<DataModel>) =>
    sendCode(params, ctx, "reset")) as unknown as (params: CodeParams) => Promise<void>,
});

type CodeParams = { identifier: string; token: string };

async function sixDigits() {
  const digits = new Uint32Array(1);
  crypto.getRandomValues(digits);
  return String(digits[0] % 1_000_000).padStart(6, "0");
}

async function sendCode(
  { identifier: email, token }: CodeParams,
  ctx: GenericActionCtx<DataModel>,
  purpose: "verify" | "reset",
) {
  const domain = email.split("@")[1]?.toLowerCase() ?? "";
  if (process.env.AUTH_DEV_CODES === "1" && TEST_DOMAINS.includes(domain)) {
    await ctx.runMutation(internal.devAccounts.storeAuthCode, { email, code: token });
    return;
  }
  await ctx.runAction(internal.sendEmail.sendCode, { to: email, code: token, minutes: CODE_MINUTES, purpose });
}
