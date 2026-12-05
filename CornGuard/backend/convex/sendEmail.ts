"use node";

import { ConvexError, v } from "convex/values";
import nodemailer from "nodemailer";
import { internal } from "./_generated/api";
import { internalAction } from "./_generated/server";

/**
 * Emails sent through the team Gmail account (SMTP with an app password). Set on the deployment,
 * never in code:
 *
 *   npx convex env set GMAIL_USER cornguard.team@gmail.com
 *   npx convex env set GMAIL_APP_PASSWORD "abcd efgh ijkl mnop"
 *
 * Optional: ADMIN_SITE_URL (e.g. https://cornguard-admin.vercel.app) adds a direct link to review emails.
 * Gmail allows about 500 messages a day from a personal account, plenty for the pilot.
 */
function gmail() {
  const user = process.env.GMAIL_USER;
  const pass = process.env.GMAIL_APP_PASSWORD;
  if (!user || !pass) return null;
  const transport = nodemailer.createTransport({
    host: "smtp.gmail.com",
    port: 465,
    secure: true,
    auth: { user, pass: pass.replace(/\s+/g, "") },
  });
  return { user, transport };
}

const esc = (s: string) => s.replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]!);

/** Sign-up / sign-in verification code, or a forgot-password code (emailOtp.ts). */
export const sendCode = internalAction({
  args: {
    to: v.string(),
    code: v.string(),
    minutes: v.number(),
    purpose: v.optional(v.union(v.literal("verify"), v.literal("reset"))),
  },
  handler: async (_ctx, { to, code, minutes, purpose }) => {
    const mail = gmail();
    if (!mail) {
      console.error("Email sending is not set up: set GMAIL_USER and GMAIL_APP_PASSWORD.");
      throw new ConvexError(SEND_FAILED);
    }
    const reset = purpose === "reset";
    const what = reset ? "password reset code" : "verification code";
    const use = reset
      ? `Enter it in the app with your new password. It expires in ${minutes} minutes.`
      : `Enter it in the app to confirm your email. It expires in ${minutes} minutes.`;
    const ignore = reset
      ? "If you didn't ask to reset your CornGuard password, you can ignore this email. Your password stays the same."
      : "If you didn't try to sign up or sign in to CornGuard, you can ignore this email.";
    const text = `Your CornGuard ${what} is ${code}\n\n${use}\n\n${ignore}`;
    const html =
      `<div style="font-family:Arial,sans-serif;font-size:15px;color:#1e261c">` +
      `<p>Your CornGuard ${what} is</p>` +
      `<p style="font-size:30px;font-weight:700;letter-spacing:6px;margin:12px 0">${code}</p>` +
      `<p>${use}</p>` +
      `<p style="color:#696a5b;font-size:13px">${esc(ignore)}</p>` +
      `</div>`;
    const subject = reset ? `Reset your CornGuard password: ${code}` : `Your CornGuard code: ${code}`;
    try {
      await mail.transport.sendMail({
        from: `"CornGuard" <${mail.user}>`,
        to,
        subject,
        text,
        html,
      });
    } catch (e) {
      console.error("Sending the code email failed:", e);
      throw new ConvexError(SEND_FAILED);
    }
  },
});

/** Shown to the user; the app matches on "code email". */
const SEND_FAILED = "We couldn't send the code email. Please try again in a few minutes.";

/**
 * Tells the admins that a potential outbreak is waiting for validation (outbreakAlerts.raisePending).
 * Goes to the team inbox and every admin with a real email. Best-effort: a failure is logged, and
 * the review still shows on the admin site (Outbreaks, with a count in the sidebar).
 */
export const sendOutbreakReview = internalAction({
  args: { outbreakId: v.id("outbreaks") },
  handler: async (ctx, { outbreakId }) => {
    const mail = gmail();
    if (!mail) {
      console.warn("Outbreak review email skipped: GMAIL_USER / GMAIL_APP_PASSWORD not set.");
      return;
    }
    const d = await ctx.runQuery(internal.outbreakAlerts.reviewEmailData, { outbreakId });
    if (!d) return; // already decided
    const to = [...new Set([mail.user.toLowerCase(), ...d.admins])];
    const level = d.level === "severe" ? "Severe" : "Moderate";
    const area = `${d.barangay}, ${d.municipality}`;
    const site = process.env.ADMIN_SITE_URL?.replace(/\/+$/, "");
    const link = site ? `${site}/outbreaks/${outbreakId}` : null;
    const numbers = d.farms !== null
      ? `${d.farms} farm(s) from ${d.farmers ?? "?"} farmer(s) reported it in the last 7 days; ` +
        `usual is ${d.baselineFarms?.toFixed(1) ?? "?"} a week, and ${level} starts at ${d.threshold ?? "?"}.`
      : "";
    const lines = [
      `A potential ${d.disease} outbreak (${level}) was detected in ${area} on ${d.detectedAt}.`,
      numbers,
      "Farmers have NOT been notified and the map shows it as \"Under review\" until an admin confirms or rejects it.",
      link ? `Review it: ${link}` : "Review it on the CornGuard admin site, under Outbreaks.",
    ].filter(Boolean);
    const html =
      `<div style="font-family:Arial,sans-serif;font-size:15px;color:#1e261c">` +
      lines.map((l) => `<p>${esc(l)}</p>`).join("") +
      (link ? `<p><a href="${esc(link)}" style="background:#2f5d3a;color:#fff;padding:10px 16px;border-radius:8px;text-decoration:none">Review outbreak</a></p>` : "") +
      `</div>`;
    try {
      await mail.transport.sendMail({
        from: `"CornGuard" <${mail.user}>`,
        to: to.join(", "),
        subject: `Needs review: ${d.disease} in ${d.barangay} (${level})`,
        text: lines.join("\n\n"),
        html,
      });
    } catch (e) {
      console.error("Outbreak review email failed:", e);
    }
  },
});
