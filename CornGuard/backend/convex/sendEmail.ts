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

/** Sign-up / sign-in verification code (emailOtp.ts). */
export const sendCode = internalAction({
  args: { to: v.string(), code: v.string(), minutes: v.number() },
  handler: async (_ctx, { to, code, minutes }) => {
    const mail = gmail();
    if (!mail) {
      console.error("Email sending is not set up: set GMAIL_USER and GMAIL_APP_PASSWORD.");
      throw new ConvexError(SEND_FAILED);
    }
    const text =
      `Your CornGuard verification code is ${code}\n\n` +
      `Enter it in the app to confirm your email. It expires in ${minutes} minutes.\n\n` +
      "If you didn't try to sign up or sign in to CornGuard, you can ignore this email.";
    const html =
      `<div style="font-family:Arial,sans-serif;font-size:15px;color:#1e261c">` +
      `<p>Your CornGuard verification code is</p>` +
      `<p style="font-size:30px;font-weight:700;letter-spacing:6px;margin:12px 0">${code}</p>` +
      `<p>Enter it in the app to confirm your email. It expires in ${minutes} minutes.</p>` +
      `<p style="color:#696a5b;font-size:13px">If you didn't try to sign up or sign in to CornGuard, you can ignore this email.</p>` +
      `</div>`;
    try {
      await mail.transport.sendMail({
        from: `"CornGuard" <${mail.user}>`,
        to,
        subject: `Your CornGuard code: ${code}`,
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
