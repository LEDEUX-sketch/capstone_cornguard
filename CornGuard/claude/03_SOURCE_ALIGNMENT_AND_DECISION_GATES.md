# CORNGUARD — SOURCE ALIGNMENT AND DECISION GATES

This file prevents developers from silently resolving conflicts in the capstone manuscript or panel minutes. Every item below must be either confirmed before the dependent feature begins or implemented in a way that remains configurable until a formal decision is made.

## D-01 — Cloud Database Choice

### Source conflict
The community implementation says **Firebase Realtime Database or Firestore**. The software stack also lists **Firebase Firestore / Realtime Database**. The database-schema narrative refers to a relational cloud database, which conflicts with Firebase's NoSQL approach.

### Development rule
Do not mix multiple cloud databases unless explicitly approved.

### Required decision
Choose one cloud datastore before Sprint 3:

- Firestore, or
- Realtime Database.

### Allowed work before decision
Developers may define logical entities, DTO/data classes, repository interfaces, security requirements, and local mocks without binding to one Firebase database implementation.

### Development-only provisioning note (2026-09-09)
A Firestore database was provisioned in the `cornguard-dev` Firebase project (Sprint 0,
`feature/firebase-setup`) so the drafted `firebase/security/firestore.rules` could actually be
deployed and validated rather than remain an untested draft. `firebase/security/storage.rules`
was not deployed (Cloud Storage requires the Blaze billing plan, deferred to Sprint 3).

This is **not** the required D-01 decision. It is a reversible, dev-only choice, approved by
Panes, to unblock rules testing. Production still requires a formal team decision — Firestore
vs. Realtime Database — before Sprint 3, per the Required decision above. If the team ultimately
chooses Realtime Database, the `cornguard-dev` Firestore instance is disposable and the schema/
security-matrix work in `firebase/` does not need to change, since it was written implementation-
agnostic per the Allowed work rule.

### Sprint 3 continuation note (2026-09-21)
Ligue and Acenas are unavailable to participate in the formal D-01 decision this file requires
before Sprint 3 work begins. Rather than block all Sprint 3 Panes work indefinitely, development
continued against Firestore — it is already the live, tested `cornguard-dev` database, and it is
what the manuscript's own architecture diagram (Figure 6) already depicts. **This is explicitly
not the required three-person team decision** — it is a pragmatic, transparently-recorded
continuation by Panes alone, made because the alternative was stalling all community-module work
indefinitely. The Required decision above is still open. If Ligue or Acenas object once available,
or the team later picks Realtime Database, the Sprint 3 Firestore-specific code (community
repository, indexes) needs rework — the schema and security matrix themselves do not, for the same
reason given in the note above.

### Resolved
D-01 is closed: the project moved from Firestore to **Convex** (database, auth, file storage, and
server functions in one), not Realtime Database — superseding both options this file originally
posed. Reason on record: Firebase's free (Spark) plan lacks the image storage and server
functions the app needs, and Convex's repository-interface-first approach meant the switch didn't
require rewriting the interfaces defined under "Allowed work before decision" above. Firebase
Cloud Messaging is kept, for push delivery only. See `backend/README.md` (the Convex backend and
what it replaces, file by file) and `android/README.md`'s own D-01 note. The Firestore-specific
history above is kept for context; it no longer describes the current backend.

---

## D-02 — Agricultural Technician Role

### Source conflict
The architecture and use-case sections list Farmer and System Administrator. The community implementation introduces an optional Agricultural Technician who can verify posts and provide expert replies. The ERD narrative also references farmers and technicians communicating.

### Development rule
Do not expose a technician role in production authentication or UI until the role is formally approved and its permissions are defined.

### Required decision
Confirm whether Agricultural Technician is:

- a full system role,
- an admin subtype,
- a verified community badge/permission, or
- removed from MVP.

### Recommended data preparation
Keep role/verification fields extensible so the role can be added without destructive migration.

---

## D-03 — Farm Entity and Farm Ownership

### Source conflict
The manuscript repeatedly says diagnosis history is per-farm, but the displayed ERD does not clearly contain a dedicated FARM entity. The panel explicitly required farm information, farm-owner association, farm location, and multiple diagnosis records per farm.

### Development rule
The cloud/local data contract must reserve a Farm structure. Do not finalize database rules until cardinality is approved.

### Required decision
Confirm:

- Can one farmer own multiple farms?
- Can one farm have multiple registered users?
- Is farm location one point, a barangay/municipality label, or a mapped boundary?
- Which farm fields are required at registration?

### Provisional safe design
Use IDs rather than embedding all farm information into User or DiagnosisRecord. This keeps the schema compatible with either one-to-one or one-to-many ownership after approval.

### Development decision (Nov 2026, instructor's suggestion)
- One farmer can own **many** farms; each farm has **one** owner (no shared farms).
- A farm's location is a **map pin** plus the Bukidnon barangay it falls in (resolved from the bundled boundaries). Farms outside Bukidnon can't be saved.
- Farms are **private**: only the owner can list them or see their pins. A farm's location leaves the owner only with a scan they choose to share from it.
- A shared scan can be filed at one of the farmer's farms (its barangay and pin); otherwise under the farmer's Settings barangay. Outbreak counting stays one per farmer per barangay.
- Required at creation: a name and a pin inside Bukidnon.

---

## D-04 — Model Input Normalization

### Source conflict
The data-preprocessing section states MobileNetV2 preprocessing scales pixels to **[-1, 1]**. A later algorithm section describes normalization to **[0, 1]**.

### Development rule
The Android app must never guess preprocessing.

### Required decision
Acenas must publish the exact preprocessing contract used by the final exported `.tflite` model. Ligue must implement that exact contract and validate against a Python reference inference.

### Merge gate
No final TFLite integration PR may merge until model preprocessing is frozen and documented in `09_ML_MODEL_CONTRACT.md` or its project-local equivalent.

### Pragmatic solo-context continuation (ml/ training pipeline)
`ml/config.py` defaults `NORMALIZATION_MODE` to `[-1, 1]` MobileNetV2 preprocessing
(`tf.keras.applications.mobilenet_v2.preprocess_input`) so the training pipeline is real,
runnable code rather than blocked indefinitely on this gate. **This is not Acenas's frozen
decision** — it is a solo-context default, same treatment as the D-01/D-10 continuations
elsewhere in this file. No trained model has been produced with it; nothing on the Android side
implements final preprocessing yet (`PlaceholderCornLeafClassifier` still throws unconditionally,
per the merge gate above). Whoever runs the first real training run intended for evaluation must
revisit this value first.

---

## D-05 — Dataset Split

### Source conflict
The dataset section specifies 70% training / 15% validation / 15% testing. The testing section later says the held-out test set will comprise a minimum of 20% of the total dataset.

### Development rule
Do not claim final model evaluation compliance until this is harmonized.

### Required decision
Adviser/research team must approve the final split.

### Documentation requirement
The final report must record:

- exact number of images per split,
- per-class counts,
- random seed,
- whether local Bukidnon images are included in each split,
- whether augmentation is training-only.

### Pragmatic solo-context continuation (ml/ training pipeline)
`ml/config.py` defaults `TRAIN_SPLIT`/`VAL_SPLIT`/`TEST_SPLIT` to 70/15/15 so
`prepare_dataset.py` can produce a real stratified manifest rather than being blocked on this
gate. **This is not the adviser/research team's approved split** — same treatment as the D-01/D-10
continuations elsewhere in this file. No dataset manifest or trained model has actually been
produced with it (`ml/data/raw/` is empty). Whoever runs the first real training run intended for
evaluation must get the split approved first, per the Required decision above.

---

## D-06 — Inference Response-Time Requirement

### Source conflict
One section says classification result must appear within **3 seconds** on a mid-range Android device. Detailed NFR-01 says **less than 2.0 seconds**.

### Engineering rule
Target <2.0 seconds for the development acceptance gate because it satisfies both stated limits.

### Measurement rule
Measure end-to-end time from prepared input submission to result rendering, and separately log raw model inference time.

---

## D-07 — Outbreak Definition and Alert Thresholds

### Source gap
The study requires heatmaps and severe-outbreak notifications, but no approved numerical outbreak threshold is defined. The panel explicitly required expert-backed outbreak parameters, safeguards against false alarms, confidence thresholds, repeated detections/reports, and validation before public alerts.

### Development rule
Do not hardcode a production outbreak threshold.

### Required expert decision
Agricultural experts/adviser must approve parameters such as:

- minimum model confidence for a report to contribute to outbreak aggregation,
- minimum number of independent reports/detections,
- time window,
- geographic radius or administrative area,
- verification requirement,
- severity levels,
- suppression/cooldown behavior for repeated alerts.

### Development approach
Implement a configurable rule structure and use clearly marked development-only values for testing.

---

## D-08 — Community Content Verification

### Source conflict
The limitation section says there is no automated fact-checking or expert moderation, while the community-role section gives Agricultural Technicians the ability to mark posts verified. The panel also required validation procedures before disease reports are publicly displayed or used for alerts.

### Development rule
Separate **community post visibility** from **outbreak verification**.

Until role/validation rules are approved:

- Posts may be displayed as user-generated reports with an `unverified` status.
- Unverified posts must not be treated as confirmed outbreaks.
- Production outbreak alerts must remain disabled or require approved validation criteria.

---

## D-09 — Administrator Platform

### Source gap
The system includes an Administrator but does not clearly fix the administrator interface as Android, web, or Firebase console/backend tooling. The panel only says web-based monitoring should be explored as a possibility.

### Development rule
Do not create a separate web application unless approved.

### Work that may proceed
Implement administrator authorization, moderation data structures, security rules, and backend operations independently from a final admin UI platform.

---

## D-10 — GIS/Map SDK Provider

### Source gap
GIS mapping and heatmaps are required, but the manuscript does not clearly specify a map SDK/provider.

### Development rule
Do not commit provider-specific architecture until the team selects one based on Android compatibility, cost, offline/low-connectivity behavior, heatmap support, key restrictions, and academic/project constraints.

### Sprint 4 continuation note (2026-09-21)
Same circumstance as the D-01 continuation note above: Ligue and Acenas are unavailable, and the
Map screen's rendering is blocked without a provider pick. **This is a pragmatic solo lean, not
the required team decision**, and unlike D-01 it does not even bind any code yet — only the GIS
*data* layer (nearby-report queries, heatmap aggregation) is built this sprint, and that layer is
already provider-agnostic per `firebase/gis/gis-service-interface.md` (no map-SDK types). The
actual rendering/map-SDK dependency stays undone.

If a pick becomes necessary later (e.g. for Ligue's Map screen before the team formally decides):
**osmdroid (OpenStreetMap)** is the pragmatic lean over Google Maps Platform or Mapbox, specifically
because it needs no billing account / API key at all — Google Maps Platform requires a GCP billing
account the same way Blaze does for Storage/Functions (already a repeated blocker this sprint), and
Mapbox's free tier still requires an account + token. osmdroid also supports offline tile caching,
which fits the project's own "offline/low-connectivity behavior" criterion better for
Bukidnon field conditions. Its tradeoff: no official heatmap overlay library as polished as Google's
`android-maps-utils`, so a heatmap layer would need a community library or custom overlay — a cost
worth paying to avoid another billing-account wall. This is Ligue's call to make or override when
he reaches the Map screen (Sprint 4/5, `feature/map-ui`), not something this note locks in.

---

## D-11 — Public Diagnosis Record vs Local-Only Scan

### Source gap
The study requires local diagnosis history and cloud/community disease monitoring, but not every private scan is explicitly required to be uploaded.

### Development rule
Default local scans to private/local history. Upload/share only when the approved workflow requires it or the farmer explicitly shares a report. This avoids turning every test scan into a public outbreak signal.

---

## D-12 — Model and Disease Validation by Agricultural Experts

### Panel requirement
The panel requires qualified validators capable of determining whether disease detections are correct, including agricultural experts, technicians, or experienced farmers where possible.

### Development/testing rule
Farmer UAT and IT expert evaluation are not substitutes for agricultural diagnosis validation.

The project must separately document:

- who validates field disease labels,
- how ground truth is established,
- which samples are expert-confirmed,
- how disagreements are handled,
- how field-model results are compared with actual disease observations.

---

## D-13 — Demonstration Farm-Area Layer, Farm-Level Heat and Impact Zones

### Status
**Approved (2026-12-04)** by the instructor, with the mock-ups, as reported by the team. Amended at
gate G1 the same day: farmland includes grassland, the demo areas are stored in the database, and the
demo layer is on by default. Fill in the "Approved by" line below.

### Source gap
The study requires GIS mapping and heatmaps, and the panel asked for farm information and farm
location (D-03). CornGuard colours whole barangays, and a farm is a private map pin. No farm
boundary data exists: there is no public dataset of farm parcels for Bukidnon (the DA's RSBSA
registry is restricted personal data). The team wants to demonstrate how a farm-level map could
work: each farm coloured by the disease shared from it, a card per farm, and a view of which nearby
farms, in any barangay, could be affected.

### Proposed decision (Decision Log Template)
- **Decision ID:** D-13
- **Date:** 2026-12-04 (proposed)
- **Decision:**
  1. Add a **demonstration farm-area layer**: made-up polygons labelled "Simulated farm area (demo)"
     everywhere (data, map, popups). They are not farms, are never linked to a user, and never count
     toward outbreak levels or alerts.
  2. Province and barangay outlines stay the NAMRIA/PSA boundaries already bundled
     (`bukidnon-barangays.json`). Only barangays with farmland get demo areas: at least **25 ha** of
     farmland in ESA WorldCover 2021 (10 m, CC BY 4.0), counted as cropland **plus grassland**
     (classes 40 and 30; chosen at G1 because WorldCover labels much upland and fallow corn as
     grassland, so some areas may sit on pasture). Each included barangay gets 3, 4 or 5 areas
     (under 200 ha of farmland: 3; under 1,000 ha: 4; otherwise 5), placed on farmland: 1,736 areas
     in 446 of 464 barangays. Every value is a development value set in one place
     (`gis/demo-farm-areas/rules.py`).
  3. **Farm-level heat (demo):** while the demo layer is on, the map colours each demo farm by the
     highest outbreak level among the diseases shared from it, and barangays show as outlines.
     "Severity" on a farm means the outbreak level of that disease in the farm's barangay (from the
     existing outbreak rules and admin review, D-07); CornGuard does not measure how badly a farm is
     affected. Where the barangay has no level for that disease yet, the farm shows the sample level
     stored with the demo data. The demo farms' shared reports are sample data. The layer is **on by
     default**; with it off, the map is the current barangay heat.
  4. **Farm card:** tapping a farm shows the diseases present, each one's level, report count, AI
     confidence, verification status and when it was shared.
  5. **Impact zone:** a circle of 500 m, 1 km, 2 km or 5 km around the selected farm (or the
     farmer's own farm pin, computed on the phone) lists the farms inside it and their barangays,
     across barangay and municipal lines. It is a distance check, not a prediction, and has no
     hazard-specific defaults (same rule as D-07).
  6. **Stored in the database** (amended at G1): the generated demo areas and their sample reports
     are rows of a separate Convex table, `demoFarmAreas`, loaded with `npx convex import` from the
     generator's output and read by signed-in map users. The table is not linked to `users` or
     `farms`, and outbreak counting, baselines and alerts never read it. A build switch can hide the
     layer in the app, for example in a release build.
- **Approved by:** ____________________ (name, position, date)
- **Reason:** Demonstrates farm-level monitoring without inventing real farm records, without
  exposing private farm locations (D-03 unchanged), and without changing the outbreak rules.
- **Files/contracts affected:** `08_DATA_AND_INTEGRATION_CONTRACT.md` (DemoFarmArea,
  ImpactZoneSummary); `backend/convex/schema.ts` and `demoFarmAreas.ts`;
  `docs/DEMO_FARM_AREA_METHOD.md`; `gis/demo-farm-areas/`; the app map
  (`outbreak-map.html`, `MapFragment.kt`, `MapWebViewHolder.kt`); the admin map (`MapPage.tsx`);
  `THIRD_PARTY_NOTICES.md`.
- **Migration or refactor required:** a new table only (no change to existing tables). Removing the
  demo is `npx convex import --table demoFarmAreas --replace` with an empty file, or dropping the
  table. Real farm outlines later (farmer-drawn, which would amend D-03) would be an optional field
  on `farms`, not rows in this table.

### Development rule
Until approved, work stays on feature branches. Demo areas must always be labelled as simulated and
must never feed outbreak counting, baselines or notifications.

---

## Decision Log Template

Record every resolved item using:

- Decision ID
- Date
- Decision
- Approved by
- Reason
- Files/contracts affected
- Migration or refactor required

Never resolve a source conflict only inside code comments or chat messages.
