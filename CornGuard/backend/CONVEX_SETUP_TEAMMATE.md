# Connecting to the CornGuard Convex deployment (shared account)

This guide is for a teammate who logs in to Convex with the **existing team account**.
You are **not** creating a new backend. You are connecting to the dev deployment that the
Android app and the admin site already use. It is already set up: sign-in keys, Gmail, FCM
push, the first admin and the demo farm areas are all done.

For setting up a brand-new deployment from scratch, see [README.md](README.md#first-time-setup).

---

## Do you need Convex at all?

If you only need to **build and run the Android app**, you don't need to log in to Convex.
Skip to [step 3](#3-point-the-clients-at-the-deployment) and ask Acenas for the deployment URL.

You only need steps 1–2 if you will **change backend code** in `backend/convex/`.

---

## 1. Get the latest code

```powershell
git pull
```

Use the branch Acenas tells you to. **Before you go on, check with Acenas that their backend
changes are committed and pushed** (see [Risks](#risks)).

## 2. Install and connect

```powershell
cd CornGuard\backend
npm install
npx convex dev
```

- Log in with the shared account when it asks.
- When it asks which project to use, choose the **existing CornGuard project**.
  **Don't create a new project.**
- This creates `backend/.env.local` (git ignores it) with `CONVEX_DEPLOYMENT`, `CONVEX_URL`
  and `CONVEX_SITE_URL`.
- `npx convex dev` keeps running and pushes your backend changes every time you save. Stop it
  with `Ctrl+C` when you aren't working on the backend.

## 3. Point the clients at the deployment

**Android app:** add this line to `android/local.properties` (git ignores that file):

```properties
convex.url=https://<name>.convex.cloud
```

**Admin web** (only if you work on it): create `admin-web/.env.local`:

```
VITE_CONVEX_URL=https://<name>.convex.cloud
```

The URL is the `CONVEX_URL` value in `backend/.env.local`. You can also get it from Acenas.

## 4. Check that it works

```powershell
npm run typecheck
npm run test:rules
```

Both run on your machine only. They don't change anything on the deployment.

---

## Do NOT run these

The deployment is already configured. These commands would break it or overwrite real data.

| Command | What goes wrong |
|---|---|
| `npx @convex-dev/auth` | If you accept the prompt to overwrite, it makes new sign-in keys and **logs out every user**. |
| `npx convex env set ...` | Gmail, FCM and the other settings are already set. Changing them can break emails or push notifications. |
| `npx convex run admin:bootstrapFirstAdmin ...` | There is already an admin account. |
| `npx convex import ... --replace` | **Erases** the demo farm areas and loads them again. |
| `node scripts/smoke-test.mjs` | Fills the cleaned-up dev data with test accounts, posts and scans. |
| `npx convex deploy` | Deploys to production. Only do this if the team has agreed to it. |
| Anything with `purgeTestData` | Deletes data. Ask first. |

If you aren't sure whether a command writes to the deployment, ask before you run it.

---

## Risks

**`npx convex dev` replaces the backend code on the shared deployment with yours.**
Whatever is in your `backend/convex/` folder becomes the live dev backend for the whole team.
- If your copy is older than what's deployed (for example, someone else's changes aren't
  committed yet), you will **undo their changes** on the server. Any push may also fail if the
  saved data uses fields that your `schema.ts` doesn't have.
- Before you start `npx convex dev`, always pull, and check with the team that nobody has
  backend changes that aren't pushed.
- Don't run `npx convex dev` at the same time as another teammate. You will keep overwriting
  each other's code.

**The shared login gives access to the whole account.** You can see billing, team settings
and every project in it. Only change what you need for CornGuard.

---

## Quick reference

| Task | Command |
|---|---|
| Push backend changes and keep watching | `npx convex dev` |
| Push once, then exit | `npx convex dev --once` |
| Open the dashboard (data, logs, functions) | `npx convex dashboard` |
| Show the current settings (read-only) | `npx convex env list` |
| Watch the function logs | `npx convex logs` |
