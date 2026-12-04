# Handoff: in-app leaf camera, 80 % scan review, demo farms outside Bukidnon

**For:** the CornGuard team
**Date:** 2026-12-05 (work done 2026-12-04)
**Branch:** `feature/leaf-camera-guide`, pushed to `origin`. **Not merged.** It sits on top of the other branches below, so it holds all four changes.
**What you need to do:** test the camera on a real phone (§5), and read §6 before any release build.

---

## 1. Branches

| Branch | On GitHub | What it holds |
|---|---|---|
| `feature/scan-review-threshold` | yes | 80 % auto-verify rule, "why it waits" for admins, result-sheet notices (§2) |
| `feature/demo-outside-bukidnon` | yes | Demo switch to save a farm walked outside Bukidnon (§3). Built on `feature/farm-boundary-gps-scan` |
| `demo/farm-boundary-plus-scan-review` | through the branch below | Merge of the two above, for the dev deployment and the live demo |
| `feature/leaf-camera-guide` | yes | The merge above **plus** the farm-sync fix (§4.4) and the in-app leaf camera (§4) |

Dev Convex (`upbeat-camel-718`) runs `feature/leaf-camera-guide`. Old app builds (0.2.6.6) can't share to the map against it; use a build from this branch.

---

## 2. Scan review: auto-verify at 80 %

**Why:** in a 56-photo test of model v5, the old 60 % cut-off let 5 of 49 auto-verified scans through wrong; at 80 % it was 1 of 35 (`SCAN_REVIEW_THRESHOLD.md`).

### Rule (`backend/convex/lib/scanReview.ts`, one place for the backend)

A shared scan is **verified automatically** only if all three hold. Otherwise it waits in the admin's Review queue, with the reasons:

| Reason | When |
|---|---|
| `low_confidence` | confidence below **0.80** |
| `no_photo` | shared without a photo |
| `old_scan` | photo taken more than **14 days** before it was shared |

A scan taken outside every farm (`outsideFarm`) is never auto-verified (farm-boundary rule, kept).

### Changes

| Where | Change |
|---|---|
| `diagnosisRecords.ts` `share` | uses `autoVerifies(...)` |
| `admin.ts` `listRecords` | each unverified row has `reviewReasons` (empty for `outsideFarm`) |
| Admin web, Review page | "Why it's here" column (unverified tab only), a ≥ 80 % note, and a "How to tell the diseases apart" help box |
| Admin web, verification history | an automatic verification is labelled without a percentage |
| App `ConfidenceBand.kt` | `AUTO_VERIFY_AT = 0.80`, `RETAKE_BELOW = 0.60`. **Keep in sync with the backend value.** |
| App result sheet | 60–79 %: "If you share this, an admin checks it before it counts on the map." Below 60 %: retake advice, as before |

**Tests:** `npm run test:rules` (49 pass), smoke test 79/80. Testing Guide M-RES-01a, W-REV-03a.
**Open:** decision gate D-07, where an agricultural expert or the adviser approves 80 %. The disease-guide wording needs the agriculturist's OK.

---

## 3. Demo switch: farms outside Bukidnon

**Why:** the live demo happens outside Bukidnon on a phone. Normally a walked farm must be inside a Bukidnon barangay.

- Turned on by `demo.farmsAnywhere=true` in `CornGuard/android/local.properties` (not in git), which becomes `BuildConfig.DEMO_FARMS_ANYWHERE`.
- With it on, a farm walked outside Bukidnon shows "This farm is outside Bukidnon. Demo build: pick the Bukidnon barangay it should count in." plus a **Pick a barangay (demo)** button. The boundary stays where it was walked, so the 100 m rule still works at the real spot.
- Off by default. No backend change.
- The app's map search still only covers Bukidnon.

> **Remove `demo.farmsAnywhere` from `local.properties` before building any APK for farmers or a release.** It is on right now on Marc's PC.

---

## 4. In-app leaf camera with a fixed box

### 4.1 Why a fixed box, not the panel's "auto bounding box"

The panel asked for the camera to draw a box around the leaves by itself. Our models **classify a whole image; they can't find where a leaf is**. A self-moving box would need a new object-detection model trained on hand-boxed corn photos, which we don't have, and we decided not to retrain. Our field test also showed that one leaf filling the photo gives correct answers, while wide shots give confidently wrong ones.

So the camera shows a **fixed box**, the farmer moves the phone, and the app checks what's inside the box live.

### 4.2 What the farmer sees

1. **Scan → Open Camera** opens the camera inside the app: "Put one corn leaf in the box".
2. The box is checked about **3 times a second**: is it corn, sharp, steady, not too dark, no glare.
3. **One hint at a time** (in this order):
   - "Point the box at a corn leaf so the leaf fills it"
   - "Too dark. Move to better light."
   - "Too bright. Move out of direct sunlight or shade the leaf."
   - "Hold still"
4. **Grid squares** inside the box are shaded where the photo is unclear (blurry, dark or too bright). This is photo quality only, **never where a disease is**.
5. When everything passes, the box turns **green** ("Corn leaf detected. Take the photo.") and **Take photo** turns on.
6. The photo is cut to the box. **The same square** goes to the corn check and the disease model, and is what History saves.
7. If the in-app camera can't open on a phone, the app says so and uses the phone's camera app with the old "Frame the leaf" drag-the-box step.

### 4.3 Files

| File | What |
|---|---|
| `ui/scan/LeafCameraController.kt` (new) | CameraX: preview, live check, photo. All three bound with the preview's ViewPort, so the box on screen = the box checked = the box cut from the photo |
| `ui/scan/LeafBox.kt` (new) | Box position and size (pure, tested) |
| `ui/scan/LeafQuality.kt` (new) | Quality checks, grid, hint order (pure Kotlin, tested) |
| `ui/scan/LeafBoxOverlayView.kt` (new) | Dimmed outside, box, shaded squares, green when ready |
| `assets/capture_config.json` (new) | All thresholds. **Development values, not validated** |
| `ui/scan/ScanFragment.kt` | Opens the in-app camera, handles the photo, fallback |
| `model/TfliteCornGate.kt`, `TfliteCornLeafClassifier.kt` | `@Synchronized` (live check and shutter can overlap) |
| `fragment_scan.xml`, `strings.xml` | Camera layer and texts |
| `libs.versions.toml`, `app/build.gradle.kts` | CameraX 1.3.4 |

Settings in `capture_config.json`:
- box: 75 % of the short edge, centred slightly above the middle (`box_center_y` 0.47)
- quality: sharpness ≥ 20, movement ≤ 14, brightness 50–220, glare ≤ 8 %
- `require_corn_to_capture: true`. If real leaves get blocked too often in the demo, set it to `false`: the hint still shows, the shutter works, and the corn check after the photo still rejects non-corn photos.

**Model input change:** the corn check used to see the whole photo; now it sees the box. This is recorded in `CornGuard/claude/09_ML_MODEL_CONTRACT.md` ("Scan input: the leaf box").

### 4.4 Bug fixed: farms disappeared after restarting the app

- **What went wrong:** at app start, the farm sync sometimes asked the server for the farmer's farms before sign-in was attached. `users.farmsForUser` answered `[]`, and the app read that as "removed on another phone" and **deleted the farms from the phone**. The farmer then got "Record your farm first" until the next sync, 15 minutes later.
- **Fix (backend only, commit `eb94ffc`):** `farmsForUser` now throws "You must be signed in." when nobody is signed in, so the sync retries after 30 s instead of deleting. Another user's farms still return `[]`. Deployed to dev; on the emulator both test farms came back after the retry.
- **This fix belongs on `feature/farm-boundary-gps-scan` too.** Please cherry-pick `eb94ffc` there if that branch is merged on its own.

---

## 5. Camera test results so far

### 5.1 Corn check on the box vs the whole photo (PC, the team's local test photos)

Same preprocessing as the app, the gate's own threshold, box at 75 % / 0.47:

| Photos | Accepted as corn: whole photo | Accepted as corn: box |
|---|---|---|
| Corn leaves (101) | 72 | **83** |
| Not corn (20) | 0 | **0** |

Cutting to the box let more real leaves through and still blocked every non-corn photo. The gate was trained on whole photos, so this is a first check, not a validation.

### 5.2 Emulator (Pixel 9 image)

| Check | Result |
|---|---|
| Camera opens in the app with the box, hint and grid | ✅ |
| Box analysed live = box drawn on screen (dumped one analysis frame and compared) | ✅ same area |
| Live check speed | ✅ about 3 per second |
| Shutter → photo → cut to box → GPS + farm check → corn check | ✅ ran end to end |
| Corn check on the emulator's fake test pattern | ✅ rejected: "corn match: 0 %", nothing saved |
| Green box / a real disease result | ❌ **can't test on the emulator**: its camera shows a coloured test pattern, not a leaf |

Two findings from the emulator:
- The emulator's analysis frames are much brighter than its preview, so its glare check always fails there. That's an emulator quirk; a real phone needs checking.
- **Fixed:** glare spread thinly over the box blocked the shutter with **no square shaded**. Now, when the whole box fails on glare, every square with real glare is shaded.

**Tests:** 97 unit tests pass (12 in `LeafQualityTest`). Debug APK 56.9 MB.

### 5.3 Still to do, on a real phone

Testing Guide **M-SCAN-09 to M-SCAN-13** (`docs/TESTING_GUIDE.md`):

| Test | Checks |
|---|---|
| M-SCAN-09 | box turns green on a real corn leaf, stays white on a wall |
| M-SCAN-10 | dark, glare, shaking: one hint, shaded squares, shutter off |
| M-SCAN-11 | History shows only the box |
| M-SCAN-12 | works in airplane mode |
| M-SCAN-13 | fallback to the phone's camera app |

Write down:
- how many real corn leaves the live check refused
- whether the preview feels slow on a low-end phone (if so, set `analyses_per_second` to 2)

Then take 10–20 corn and 10 non-corn photos through the new camera, and add the counts to the contract doc.

---

## 6. Before a release

1. Remove `demo.farmsAnywhere=true` from `local.properties` (§3).
2. Confirm `require_corn_to_capture` is `true` in `capture_config.json`.
3. D-07 approval of the 80 % cut-off (§2).
4. Decide which branches go into `develop`. None are merged. `feature/leaf-camera-guide` contains all of them, including the demo merge commit.

## 7. Known open items (not done)

- Admin Review page: the "Why it's here" column pushes the Reject button off-screen on narrow windows.
- App map: no "go to my farm" button; search is Bukidnon-only.
- Several photos per leaf (Part B of `docs/MULTI_PHOTO_LEAF_CAPTURE_PLAN.md`): not started, needs approval.
- `HANDOFF_LEAF_CAPTURE.md` is the older plan for this camera; its §8–§9 now point here.
