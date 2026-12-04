# Demo farm areas: method and limitations

This explains how CornGuard's **demonstration farm areas** are made, what they are for, and what they are not. Decision gate: **D-13** in [`claude/03_SOURCE_ALIGNMENT_AND_DECISION_GATES.md`](../CornGuard/claude/03_SOURCE_ALIGNMENT_AND_DECISION_GATES.md). Generator: [`gis/demo-farm-areas/`](../CornGuard/gis/demo-farm-areas/). All numbers are set in one place: `DEMO_RULES` in `gis/demo-farm-areas/rules.py`.

> **Status:** approved (D-13, 2026-12-04). Approved by: ____________________ (name, position, date).

## 1. What they are

- **Made-up polygons for demonstration.** Each one is labelled "Simulated farm area (demo)" in the data, on the maps and in popups. None is a real farm, a property line or a registered parcel, and none is linked to a CornGuard user.
- **Placed on real farmland.** Each polygon sits on farmland in ESA WorldCover 2021 (10 m land cover from Sentinel satellite images), so the map shows where farms plausibly are.
- **Stored in the database.** The generated areas and their sample reports are loaded into the Convex table `demoFarmAreas` (separate from real farms and reports), which the maps read.
- **Never used for outbreaks.** Demo areas and their sample reports never count toward outbreak levels, baselines or alerts.

**Why not real farms?** No public dataset of farm parcels exists for Bukidnon. The DA's RSBSA registry records farm parcels, but it is personal data under the Data Privacy Act and not available to this project. CornGuard's own farms are private pins (D-03).

## 2. How they are made

1. **Boundaries.** The province and barangay outlines are the NAMRIA/PSA boundaries already bundled with CornGuard (`bukidnon-barangays.json`, from OCHA COD-AB). The province outline is the 464 barangays merged.
2. **Farmland per barangay.** The WorldCover cropland (class 40) and grassland (class 30) pixels inside each barangay, staying 30 m in from its border, are counted in hectares. Grassland is included because WorldCover labels much upland and fallow corn in Bukidnon as grassland: with cropland alone, most of Damulog, Kibawe, Kitaotao and Malitbog was left out (355 of 464 barangays included); with both, 446 are. Below, "cropland" means these two classes.
3. **Which barangays are included.** Only barangays with at least **25 ha** of cropland. Barangays with little or no farmland (town centres, forest) are left out and listed in the generator's report.
4. **How many per barangay.** 3 if it has under 200 ha of cropland, 4 if under 1,000 ha, otherwise 5.
5. **Where.** Spots are chosen on cropland patches of at least 1 ha, as far apart from each other as possible (at least 300 m), so they spread across the barangay.
6. **Shape.** At each spot, a four-sided plot of 0.5–3 ha with a 1:1 to 1:3 aspect ratio, turned to follow the local farmland, with its corners nudged slightly so it looks hand-drawn, then trimmed to the cropland. It is kept only if it is at least 0.3 ha, has at least 70% cropland under it, lies inside its barangay, and keeps at least 30 m from every other area.
7. **Reproducible.** A fixed random seed means the same inputs always give the same file.
8. **Sample reports.** For the farm card, some demo areas get sample shared reports (disease, count, AI confidence, days ago, and a sample level used only where the barangay has no real level). These are clearly demo data.
9. **Result (2026-12-04 run).** 1,736 areas in 446 of 464 barangays (18 left out, all town centres or forest); median 0.72 ha (0.30–2.90 ha); median 98% farmland under each area, minimum 71%.
10. **Loading.** `npx convex import --table demoFarmAreas --replace` with the generator's `out/demo-farm-areas.convex.jsonl` (see `gis/demo-farm-areas/README.md`).

## 3. How the map uses them

- **On by default.** Turning the layer off returns the map to the barangay heat.
- **Farm-level heat (demo):** each demo farm is coloured by the highest level among the diseases shared from it. A farm's level for a disease is the **outbreak level of that disease in its barangay** (the existing rule, [`OUTBREAK_DETECTION_METHOD.md`](OUTBREAK_DETECTION_METHOD.md)); where the barangay has no level yet, the sample level. CornGuard does not measure how badly a farm is affected.
- **Farm card:** the diseases present, each one's level, report count, AI confidence, verification and date.
- **Impact zone:** a circle of 500 m, 1 km, 2 km or 5 km around the selected farm, or around the farmer's own farm pin (worked out on the phone). It lists the farms inside it and their barangays, across barangay and municipal lines. It is a **distance check, not a prediction** of how a problem spreads.

## 4. Limitations

1. **Not real farms.** Positions, shapes and sizes are invented. They show how a farm-level map would work, not where any farm is.
2. **Land cover can be wrong.** WorldCover's overall accuracy is about 77% worldwide (2021 v200). Some cropland is missed and some grassland or plantation is counted as cropland, so a few demo areas may fall on non-farmland. A manual spot check over satellite imagery is part of the process (gate G2).
3. **Cropland is not only corn, and grassland is not only corn.** Rice, sugarcane, pineapple and vegetables are all "cropland"; counting grassland also takes in some cattle pasture.
4. **Boundary precision.** The NAMRIA/PSA outlines are simplified, so areas near a border may in reality belong to the neighbouring barangay.
5. **Distance is not spread.** Flooding follows water flow, and diseases follow wind and planting. The impact zone only measures distance.
6. **All numbers are development values** until approved (D-13).

## 5. Sources

1. **ESA WorldCover 10 m 2021 v200.** Zanaga, D. et al. (2022). doi:10.5281/zenodo.7254221. CC BY 4.0. "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium." https://esa-worldcover.org
2. **NAMRIA / PSA administrative boundaries** (OCHA COD-AB Philippines), via faeldon/philippines-json-maps v1.1.1. CC BY-IGO 3.0. See [`THIRD_PARTY_NOTICES.md`](../CornGuard/THIRD_PARTY_NOTICES.md).
