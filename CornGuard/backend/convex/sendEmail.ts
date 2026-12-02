"use node";

import { ConvexError, v } from "convex/values";
import nodemailer from "nodemailer";
import { internalAction } from "./_generated/server";

/**
 * Sends a CornGuard sign-up / sign-in verification code by email, through the team Gmail account
 * (SMTP with an app password). Set on the deployment, never in code:
 *
 *   npx convex env set GMAIL_USER cornguard.team@gmail.com
 *   npx convex env set GMAIL_APP_PASSWORD "abcd efgh ijkl mnop"
 *
 * Gmail allows about 500 messages a day from a personal account, plenty for the pilot.
 */
export const sendCode = internalAction({
  args: { to: v.string(), code: v.string(), minutes: v.number() },
  handler: async (_ctx, { to, code, minutes }) => {
    const user = process.env.GMAIL_USER;
    const pass = process.env.GMAIL_APP_PASSWORD;
    if (!user || !pass) {
      console.error("Email sending is not set up: set GMAIL_USER and GMAIL_APP_PASSWORD.");
      throw new ConvexError(SEND_FAILED);
    }
    const transport = nodemailer.createTransport({
      host: "smtp.gmail.com",
      port: 465,
      secure: true,
      auth: { user, pass: pass.replace(/\s+/g, "") },
    });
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
      await transport.sendMail({
        from: `"CornGuard" <${user}>`,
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
