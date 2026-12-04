# Handoff: farm boundaries (GPS) and camera-only, location-checked scans

**For:** Marc Acenas (database admin and deployment)
**Date:** 2026-12-04
**Branch:** `feature/farm-boundary-gps-scan` (created from `develop`), pushed to `origin`. Not merged yet.
**What you need to do:** deploy the backend changes below, check them, then help with the remaining steps at the end.

---

## 1. What the feature does

1. **Farm boundary by GPS.** A farmer records a farm by walking around its edge with the app: **Start**, walk the edge, **Stop**, name it, **Save**. The app saves the boundary (a polygon of GPS points) on the phone first, so recording works offline. It uploads to Convex when the phone is online.
   - When creating an account, recording a farm is **optional** (a button on the Create Account form).
   - Before a signed-in farmer can **scan**, they must have at least one recorded farm.
   - This replaces the old "drop a pin on the map" Add Farm screen.
2. **Scans come from the camera only.** Picking a photo from the gallery was removed. A signed-in farmer's scan needs a fresh GPS fix; without one, the photo is refused. Each saved scan stores when and where it was taken.
3. **The 100 m farm rule.**
   - Photo taken **inside a farm or within 100 m of its edge**: filed at that farm and can be shared to Community / the Outbreak Map as before.
   - Photo taken **more than 100 m from every farm**: kept on the phone, and it **can be uploaded as the farmer's own record**. It must **never** appear on the Outbreak Map, heatmap or alerts, and can't be linked to a Community post. The server enforces this.
4. **Guests** (not signed in) can scan with the camera and see the result, but nothing is saved or uploaded.

---

## 2. Database changes (Convex, `CornGuard/backend/convex/schema.ts`)

All new fields are **optional**, so existing documents stay valid. **No data migration or backfill is needed.**

### Table `farms`

| Field | Type | Meaning |
|---|---|---|
| `boundary` | `optional(array({ lat: number, lng: number }))` | The walked edge. 3–1000 points. Older pin-only farms have none. |
| `areaSqM` | `optional(number)` | Area in m². Must be > 0 and ≤ 5,000,000 (500 ha). |
| `recordedAt` | `optional(number)` | When it was walked (epoch ms, phone clock). |
| `clientId` | `optional(string)` | The app's own id for the farm (UUID). Makes retried offline uploads idempotent. |

New index: **`by_owner_and_clientId`** on `["ownerId", "clientId"]`. The `farms` table is small (at most 5 per user), so the index builds quickly. It doesn't need to be staged.

`latitude` / `longitude` stay as they were. For a new farm they hold the middle of the boundary.

### Table `diagnosisRecords`

| Field | Type | Meaning |
|---|---|---|
| `outsideFarm` | `optional(boolean)` | `true` = the photo was taken more than 100 m from every farm the farmer recorded. Record only: never verified, never on the map. Its `barangay` / `municipality` may be empty strings (for example, a photo taken outside Bukidnon). |

---

## 3. Function changes

| File | Function | Change |
|---|---|---|
| `users.ts` | `createFarm` | New optional args `clientId`, `boundary`, `areaSqM`, `recordedAt`. If `clientId` was already saved for this owner, it returns the existing farm id instead of inserting again. Validates point count, coordinates and area. |
| `users.ts` | `farmsForUser` | Also returns `boundary`, `areaSqM`, `recordedAt`, `clientId` (each `null` when absent). |
| `diagnosisRecords.ts` | `share` | New optional arg `outsideFarm`. When true: no `farmId` allowed, never auto-verified, a blank barangay is accepted, and the outbreak recompute is **not** scheduled. `toRecord` also returns `outsideFarm`. |
| `admin.ts` | `setRecordVerification` | Refuses to verify an `outsideFarm` scan. Rejecting it is still allowed. |
| `admin.ts` | `listRecords` | The `unverified` (review queue) list leaves out `outsideFarm` scans. Each row now has `outsideFarm`. |
| `admin.ts` | `stats` | `scansUnverified` no longer counts `outsideFarm` scans. New field `scansOutsideFarm`. |
| `admin.ts` | area evidence (the outbreak review screen's scan list) | Leaves out `outsideFarm` scans. |
| `posts.ts` | `create` | Refuses a post whose `linkedDiagnosisRecordId` is an `outsideFarm` scan. |

**Why outside-farm scans can't reach the map:** every map, heatmap, outbreak-alert and weekly-report calculation reads **verified** scans only. An outside-farm scan can never become verified: not automatically, and not by an admin.

No new function files were added, so `convex/_generated/api.d.ts` doesn't change. `npx convex dev` / `deploy` regenerates it anyway.

### Compatibility

- **Old app versions keep working.** Every new argument is optional, and nothing they send is rejected.
- **The new app needs the new backend.** The old backend rejects the unknown `boundary` / `outsideFarm` arguments. Until you deploy, new farms stay "waiting for internet to upload" and outside-farm uploads fail. Phone data isn't lost, and it uploads automatically after the deploy.
- **Deploy order:** backend first, then hand out the new APK.

---

## 4. How to deploy

From `CornGuard/backend`, on the machine that has the deployment configured (`.env.local`):

```bash
git fetch && git checkout feature/farm-boundary-gps-scan
npm install
npm run typecheck        # tsc, must print nothing
npm run test:rules       # 42 tests, all must pass

# Dev deployment first
npx convex dev --once    # pushes schema + functions once, regenerates _generated

# Production, after the checks in section 5 pass on dev
npx convex deploy
```

Current status on the developer's machine: `typecheck` passes, `test:rules` passes 42/42. **Nothing has been deployed** (that machine has no deployment).

### Rollback

Redeploy the previous commit of `backend/` (`develop` before this branch). Documents that already have the new optional fields remain valid only while the schema still declares them. Before rolling back the schema, either keep those field declarations or remove the fields from the affected documents. The safest rollback is to roll back the **functions only** and leave the schema fields in place.

---

## 5. Checks after deploying (dev first)

In the Convex dashboard and the app (debug APK from this branch with `convex.url` pointing at dev):

1. **Schema:** `farms` shows the index `by_owner_and_clientId`. Existing farm and scan documents still validate (no deploy errors).
2. **Record a farm** in the app (walk about 20 m × 20 m outdoors). In `farms`: the new row has `boundary`, `areaSqM`, `recordedAt`, `clientId`.
3. **Offline farm:** record a farm in airplane mode, turn the network back on, and wait up to a minute. Exactly **one** new row appears (no duplicate).
4. **Scan inside or near the farm** and share it. `diagnosisRecords` has `farmId` set and no `outsideFarm`. It counts on the map as before (auto-verified if confidence ≥ 60% and the photo is attached).
5. **Scan more than 100 m from the farm** and tap "Upload to my records". In `diagnosisRecords`: `outsideFarm: true`, `verificationStatus: "unverified"`, no `farmId`. Then check:
   - It does **not** appear on the admin map or in the review queue.
   - Trying to verify it from the admin site shows an error.
   - `barangayDiseaseStats` doesn't change.
6. `node scripts/smoke-test.mjs` (end-to-end checks, see `backend/README.md`) still passes.

---

## 6. Phone database (no action for you, for information)

The app's local SQLite (Room) database goes from **version 4 to 5**:

- new table `farms` (the phone copy of farms and boundaries, with upload state);
- new column `diagnosis_records.outsideFarm` (default 0).

The migration is `AppDatabase.MIGRATION_4_5`. Existing phones upgrade in place without losing scans. The schema export is `android/app/schemas/.../5.json`. A migration test was added (`AppDatabaseMigrationTest.migrate4To5_…`), but it hasn't been run yet (see step 3 in section 7).

---

## 7. Remaining steps

| # | Step | Owner | Status |
|---|---|---|---|
| 1 | Commit the work on `feature/farm-boundary-gps-scan` and push it | Developer | ✅ Done |
| 2 | Deploy the backend to **dev** (section 4) and run the checks in section 5 | **Marc** | ❌ Not done |
| 3 | Run the instrumented tests on an emulator or phone: `./gradlew :app:connectedDebugAndroidTest` (includes the 4→5 migration test) | Developer | ❌ Not done (no device was connected) |
| 4 | **Field test outdoors on a real phone:** record a farm by walking; scan inside, at the edge (< 100 m) and far away (> 100 m); repeat with no internet; also try with GPS off and with location permission set to "approximate". Note that the screen must stay on while walking: if the phone is locked mid-walk, Android stops GPS and corners get cut. | Developer + team | ❌ Not done |
| 5 | Merge into `develop` (pull request), then deploy the backend to **production** (`npx convex deploy`) | Developer, then **Marc** | ❌ Not done |
| 6 | Bump the app version (currently `0.2.6.5`, versionCode 16) and build the release APK. Distribute it **only after** step 5. | Developer | ❌ Not done |
| 7 | **Admin website:** draw each farm's boundary on the admin map, and show an "outside farm" tag on those scans (the backend already returns `outsideFarm` and `scansOutsideFarm`) | Developer | ❌ Not built |
| 8 | **Server-side check of the 100 m rule.** Today the app decides whether a photo was near a farm and the server trusts it. To enforce it on the server, `share` would need the raw GPS point and compare it with the farm's `boundary`. | Developer (decide with the team) | ❌ Not built (decision needed) |
| 9 | **Old pin-only farms:** farms saved before this change have no boundary and don't count for scanning. Decide whether to delete them on dev/prod or let farmers re-record them (the app shows "no boundary: record a new farm to scan here"). | **Marc** + team | ❌ Decision needed |
| 10 | **Update the capstone documents:** `claude/04_DEVELOPMENT_RULES.md` rule #9 says location is optional and must never block scanning, which is no longer true. Also update the data contract (`claude/08_…`: Farm boundary, `outsideFarm`), the ERD (new fields and index), the paper's system description and the user manual (camera only, farm recording, the 100 m rule). | Developer | ❌ Not done |
| 11 | Delete this handoff file once everything above is done | Developer | — |

---

## 8. Files changed (for review)

**Backend:** `backend/convex/schema.ts`, `users.ts`, `diagnosisRecords.ts`, `admin.ts`, `posts.ts`.

**Android, new:** `location/FarmGeometry.kt`, `location/BoundaryRecording.kt`, `data/local/db/entity/FarmEntity.kt`, `data/local/db/dao/FarmDao.kt`, `data/repository/FarmRepository.kt`, `data/sync/FarmSync.kt`, `ui/profile/FarmBoundaryFragment.kt`, `ui/profile/FarmBoundaryViewModel.kt`, `res/layout/fragment_farm_boundary.xml`, `assets/map/farm-boundary.html`, `schemas/.../5.json`, tests `FarmGeometryTest.kt` and `BoundaryRecordingTest.kt`.

**Android, changed:** `ScanFragment.kt`, `ResultBottomSheet.kt`, `AuthFragment.kt`, `ProfileFragment.kt`, `FarmAdapter.kt`, `ServiceLocator.kt`, `AppDatabase.kt`, `DiagnosisRecordEntity.kt`, `Farm.kt`, `ConvexDtos.kt`, `UserFarmRepository.kt`, `ConvexUserFarmRepository.kt`, `ConvexDiagnosisSharingRepository.kt`, `DiagnosisSharingRepository.kt`, `LocationHelper.kt`, `AppPermission.kt`, `MainActivity.kt`, `AndroidManifest.xml` (storage permissions removed), layouts `fragment_scan.xml`, `fragment_auth.xml`, `sheet_result.xml`, `nav_graph.xml`, `strings.xml`, `AppDatabaseMigrationTest.kt`.

**Android, removed:** `FarmLocationPickerFragment.kt`, `fragment_farm_picker.xml`, `assets/map/farm-picker.html` (the old pin picker).

**Build status (developer machine, 2026-12-04):** app builds (`assembleDebug`); 84/84 unit tests pass (14 new); instrumented tests compile; backend `typecheck` passes and 42/42 rule tests pass.
