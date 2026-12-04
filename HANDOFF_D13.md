# Handoff: D-13 demo farm areas (Bukidnon)

Updated 2026-12-04 (session 2). Branch `feature/gis-demo-farm-areas`. **Nothing is committed.** Don't commit or push unless the user asks.
This file is a working note. Delete it, or leave it uncommitted, when the work is done.

## Where things stand (end of session 2026-12-04)

- **G0 approved** (user says the instructor approved D-13 + mock-ups; "Approved by" name still blank in D-13 and the method doc).
- **G1 decided:** `farmland_classes = [40, 30]`; default 1 (farm level = barangay's real level, sample level as fallback) approved; **default 2 changed: demo farms are STORED IN CONVEX** (table `demoFarmAreas`, loaded with `npx convex import`); default 3 changed: **toggle, on by default** (off = barangay heat).
- **Done this session:**
  - Full run: 446/464 barangays, 1,736 areas, GeoJSON sha256 `193c30d211aa`. Generator no longer copies files into android/admin; it writes `out/demo-farm-areas.convex.jsonl` (`--dry-run` removed). pytest 8 passed.
  - Backend: `demoFarmAreas` table in `schema.ts`, `convex/demoFarmAreas.ts` (`list`, signed-in only). `_generated/api.d.ts` edited BY HAND (no deployment on this machine; `npx convex dev` will regenerate it). tsc OK, 42 rule tests pass.
  - Phase 3: `admin-web/src/farmAreaProximity.ts` + `.test.mts` (7 pass, `npm test`); test file excluded from tsconfig.
  - Phase 4: `admin-web/src/components/DemoFarmLayer.tsx` (layer, dots below zoom 13, impact circle, WorldCover attribution, `FarmCard`), wired in `MapPage.tsx` (checkbox, farm heat replaces barangay heat, legend rows, explainer paragraph); CSS `.farm-card*` in admin.css. tsc + vite build OK. **Not tried in a browser** (no deployment/data here).
  - Docs updated: D-13 (approved + amendments), contract 08 (DemoFarmArea now a Convex table), method doc, generator README, backend README step 8.
- **Not done:** data not imported anywhere (no `CONVEX_DEPLOYMENT` here); G2 spot check; Phase 5 (app, needs G3); nothing committed.

## Next steps

1. User: `cd backend && npx convex dev` (regenerates `_generated`, deploys schema), then the import command in `gis/demo-farm-areas/README.md`. Check the admin map in the browser.
2. G2 spot check (~20 barangays over imagery, `out/spot-check.csv`, pass ≥ 80%). Now more important: grassland may put areas on pasture.
3. G3, then Phase 5 (app): `outbreak-map.html` layer + copy of farmAreaProximity (KEEP IN SYNC), data via the app's Convex client from `demoFarmAreas.list` (not a bundled asset any more), `MapWebViewHolder.kt` bridge `onZoneSelected`, `MapFragment.kt` sheet with `ui/map/MapZoneSummary.kt` + test, `BuildConfig` switch.

## Technical notes

- **Inputs:**
  - **Boundaries:** `admin-web/src/assets/bukidnon-barangays.json`, the NAMRIA/PSA COD-AB set via faeldon v1.1.1.
  - **PSGC codes:** joined from the pinned faeldon zip (SHA-256 `d6aedda8…a348`) by representative point. Area IDs are `{psgc}-{nn}`.
  - **Land cover:** WorldCover 2021 v200, tile N06E123. Class 40 = cropland, 30 = grassland.
  - **Projection:** geometry work is done in UTM 51N (EPSG:32651).
- **Library quirks:**
  - rasterio 1.5: `Window.round_offsets()` takes no argument. A manual window is computed instead.
  - Use `shapely.transform`, not `shapely.ops.transform`, which is deprecated.
  - `STRtree.query` needs `predicate="intersects"`. Without it, only bounding boxes are compared.
- **Side finding, not fixed:** the legend note in `android/app/src/main/assets/map/outbreak-map.html` (around line 833) says reports are shown at the barangay centre. `backend/convex/lib/mapPrivacy.ts` shows them at the exact location. Mention it to the user. Don't change it without asking.
