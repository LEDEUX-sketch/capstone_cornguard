# Demo farm areas (D-13)

Builds CornGuard's **demonstration farm areas**: made-up, farm-like polygons placed on real farmland, 3–5 in every Bukidnon barangay that has farmland. They are labelled `kind: "simulated"`, `purpose: "demo"`, are **not real farms**, and never feed outbreak counting or alerts.

- Decision gate: D-13 in `claude/03_SOURCE_ALIGNMENT_AND_DECISION_GATES.md` (approved 2026-12-04)
- Method and limitations: `docs/DEMO_FARM_AREA_METHOD.md` (repository root)
- Every tunable value: `rules.py`

## Run

```sh
cd gis/demo-farm-areas
python -m venv .venv
.venv/Scripts/python -m pip install -r requirements.txt
.venv/Scripts/python build_demo_farm_areas.py             # writes out/ only
.venv/Scripts/python -m pytest tests -q
```

The first run downloads its inputs into `.cache/` (git-ignored): the pinned NAMRIA/PSA source zip (94 MB, for PSGC codes, SHA-256 checked) and the Bukidnon window of the ESA WorldCover 2021 tile N06E123 (about 9 MB). Later runs reuse them and work offline. The same inputs and `rules.py` always give byte-identical GeoJSON.

## Outputs

| File | What |
|---|---|
| `out/demo-farm-areas.convex.jsonl` | One `demoFarmAreas` row per line: what the maps read once imported (below). |
| `out/bukidnon-demo-farm-areas.json` | Compact GeoJSON (WGS84), the same areas, for QGIS and checks. |
| `out/bukidnon-demo-farm-areas.gpkg` | Master GeoPackage: `demo_farm_areas`, `barangay_coverage` (464 barangays, included or left out), `province` (the 464 barangays merged), `run_metadata`. Open in QGIS. |
| `out/barangay-coverage.csv` | Farmland hectares, included or left out, and area count per barangay. |
| `out/REPORT.md` | Summary, per-municipality table, barangays left out, parameters and inputs. |

A Shapefile for an LGU can be exported from the GeoPackage with GDAL:
`ogr2ogr -f "ESRI Shapefile" demo_farm_areas.shp out/bukidnon-demo-farm-areas.gpkg demo_farm_areas`.

## Loading into Convex

The admin and app maps read the Convex table `demoFarmAreas` (schema in `backend/convex/schema.ts`). After a run, load or refresh it from `backend/` (a dev deployment first):

```sh
cd backend
npx convex import --table demoFarmAreas --replace ../gis/demo-farm-areas/out/demo-farm-areas.convex.jsonl
# production: add --prod
```

`--replace` swaps the whole table, so re-running is safe. To remove the demo, import an empty file the same way.
