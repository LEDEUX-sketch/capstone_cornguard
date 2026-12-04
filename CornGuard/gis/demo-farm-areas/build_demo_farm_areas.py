"""
Builds CornGuard's DEMONSTRATION farm areas: made-up farm-like polygons placed on real cropland,
3-5 per Bukidnon barangay that has farmland. Proposed in decision gate D-13; method and
limitations in docs/DEMO_FARM_AREA_METHOD.md. Every tunable value is in rules.py.

    .venv/Scripts/python build_demo_farm_areas.py   # writes out/ (GeoJSON, Convex import file, report)

The maps read the demo areas from the Convex table `demoFarmAreas` (D-13). Load them with
    cd backend && npx convex import --table demoFarmAreas --replace ../gis/demo-farm-areas/out/demo-farm-areas.convex.jsonl

Inputs (downloaded once into .cache/, then reused):
  * Barangay and province outlines: NAMRIA/PSA (OCHA COD-AB), the file already bundled with
    CornGuard (admin-web/src/assets/bukidnon-barangays.json; the app's copy is byte-identical).
  * PSGC codes: the same NAMRIA/PSA source, faeldon/philippines-json-maps v1.1.1 geojson-hires.zip
    (pinned SHA-256, as in admin-web/scripts/build-boundaries.mjs), joined by location.
  * Cropland: ESA WorldCover 10 m 2021 v200, tile N06E123 (CC BY 4.0), read for Bukidnon only.

These polygons are NOT farms. They are labelled kind="simulated", purpose="demo" and must never
feed outbreak counting, baselines or alerts.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import sys
import urllib.request
import zipfile
from collections import Counter
from datetime import date
from pathlib import Path

import geopandas as gpd
import numpy as np
import pandas as pd
import pyogrio
import rasterio
import shapely
from pyproj import Transformer
from rasterio import features
from rasterio.windows import from_bounds
from scipy import ndimage
from shapely.geometry import Polygon, mapping, shape
from shapely.geometry.polygon import orient

from rules import DEMO_RULES, DISEASES, count_for

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent  # CornGuard/
BARANGAYS = ROOT / "admin-web" / "src" / "assets" / "bukidnon-barangays.json"
CACHE = HERE / ".cache"
OUT = HERE / "out"
ASSET_NAME = "bukidnon-demo-farm-areas.json"
CONVEX_IMPORT = "demo-farm-areas.convex.jsonl"

WORLDCOVER_URL = ("https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/"
                  "ESA_WorldCover_10m_2021_v200_N06E123_Map.tif")
WORLDCOVER_CACHE = CACHE / "worldcover_2021_bukidnon.tif"
FAELDON_URL = ("https://github.com/faeldon/philippines-json-maps/releases/download/v1.1.1/"
               "geojson-hires.zip")
FAELDON_SHA256 = "d6aedda878af0884f112d992183639df61f5e74af380cf71a589055f9437a348"
FAELDON_ZIP = CACHE / "geojson-hires.zip"

UTM = "EPSG:32651"  # UTM zone 51N: metres and hectares are right for Bukidnon
TO_UTM = Transformer.from_crs("EPSG:4326", UTM, always_xy=True)
TO_WGS = Transformer.from_crs(UTM, "EPSG:4326", always_xy=True)


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _reproject(transformer):
    def apply(coords):
        x, y = transformer.transform(coords[:, 0], coords[:, 1])
        return np.column_stack([x, y])
    return apply


_UTM_FN, _WGS_FN = _reproject(TO_UTM), _reproject(TO_WGS)


def to_utm(geom):
    return shapely.transform(geom, _UTM_FN)


def to_wgs(geom):
    return shapely.transform(geom, _WGS_FN)


# ---------------------------------------------------------------------------------------------
# 1. Boundaries (NAMRIA/PSA)
# ---------------------------------------------------------------------------------------------

def load_barangays() -> gpd.GeoDataFrame:
    gdf = gpd.read_file(BARANGAYS)
    gdf = gdf.set_crs("EPSG:4326", allow_override=True)
    if len(gdf) != 464:
        raise SystemExit(f"Expected 464 barangays in {BARANGAYS}, found {len(gdf)}")
    gdf["geometry"] = gdf.geometry.make_valid()
    gdf["key"] = gdf["barangay"] + "||" + gdf["municipality"]
    if gdf["key"].duplicated().any():
        raise SystemExit("Duplicate barangay||municipality keys in the boundary file")
    return gdf


def ensure_faeldon() -> Path:
    """The pinned NAMRIA/PSA source, for PSGC codes (same file as build-boundaries.mjs)."""
    CACHE.mkdir(exist_ok=True)
    if not FAELDON_ZIP.exists():
        print("Downloading", FAELDON_URL)
        urllib.request.urlretrieve(FAELDON_URL, FAELDON_ZIP)
    if sha256(FAELDON_ZIP) != FAELDON_SHA256:
        raise SystemExit(f"{FAELDON_ZIP} does not match the pinned SHA-256")
    return FAELDON_ZIP


def join_psgc(brgy: gpd.GeoDataFrame) -> gpd.GeoDataFrame:
    """Adds `psgc` (10-digit barangay code) by location: our outlines come from the same source."""
    rows = []
    with zipfile.ZipFile(ensure_faeldon()) as z:
        for name in z.namelist():
            if "/municities/hires/bgysubmuns-municity-10013" not in name:
                continue
            for f in json.loads(z.read(name))["features"]:
                p = f["properties"]
                if p.get("geo_level") == "Bgy" and f.get("geometry"):
                    rows.append({"psgc": str(p["adm4_psgc"]), "src_name": p["adm4_en"],
                                 "geometry": shape(f["geometry"])})
    src = gpd.GeoDataFrame(rows, crs="EPSG:4326")
    src["geometry"] = src.geometry.make_valid()
    pts = brgy[["key"]].copy()
    pts = gpd.GeoDataFrame(pts, geometry=brgy.geometry.representative_point(), crs="EPSG:4326")
    joined = gpd.sjoin(pts, src, how="left", predicate="within")
    joined = joined[~joined.index.duplicated(keep="first")]
    missing = joined["psgc"].isna()
    if missing.any():
        # Fall back to the source outline with the largest overlap.
        for i in joined.index[missing]:
            g = brgy.geometry[i]
            overlap = src.geometry.intersection(g).area
            joined.loc[i, "psgc"] = src["psgc"][overlap.idxmax()]
    out = brgy.copy()
    out["psgc"] = joined["psgc"].values
    if out["psgc"].duplicated().any():
        dups = out[out["psgc"].duplicated(keep=False)][["key", "psgc"]]
        raise SystemExit(f"PSGC join is not one-to-one:\n{dups}")
    return out


# ---------------------------------------------------------------------------------------------
# 2. Farmland (ESA WorldCover 2021)
# ---------------------------------------------------------------------------------------------

def worldcover_meta() -> dict:
    req = urllib.request.Request(WORLDCOVER_URL, method="HEAD")
    with urllib.request.urlopen(req, timeout=60) as r:
        return {"etag": r.headers.get("ETag", "").strip('"'), "bytes": int(r.headers.get("Content-Length", 0))}


def ensure_worldcover(bounds) -> Path:
    """Reads only the Bukidnon window of the remote tile once and keeps it in .cache/."""
    if WORLDCOVER_CACHE.exists():
        return WORLDCOVER_CACHE
    CACHE.mkdir(exist_ok=True)
    minx, miny, maxx, maxy = bounds
    pad = 0.01
    print("Reading the Bukidnon window of", WORLDCOVER_URL)
    with rasterio.open("/vsicurl/" + WORLDCOVER_URL) as src:
        win = from_bounds(minx - pad, miny - pad, maxx + pad, maxy + pad, src.transform).round_offsets().round_lengths()
        data = src.read(1, window=win)
        profile = src.profile.copy()
        profile.update(driver="GTiff", height=data.shape[0], width=data.shape[1],
                       transform=src.window_transform(win), compress="deflate", tiled=True,
                       blockxsize=512, blockysize=512, BIGTIFF="NO")
        profile.pop("interleave", None)
        tags = src.tags()
    with rasterio.open(WORLDCOVER_CACHE, "w", **profile) as dst:
        dst.write(data, 1)
        dst.update_tags(**tags)
    return WORLDCOVER_CACHE


def pixel_area_m2(lat: np.ndarray, res_deg: float) -> np.ndarray:
    """Area of a res_deg x res_deg pixel at each latitude (WGS84 sphere approximation, ample here)."""
    r = 6371008.8
    return (math.radians(res_deg) * r) ** 2 * np.cos(np.radians(lat))


class Farmland:
    """The cached WorldCover window, with helpers to cut a barangay's cropland out of it."""

    def __init__(self, path: Path):
        self.ds = rasterio.open(path)
        self.data = self.ds.read(1)
        self.transform = self.ds.transform
        self.res = self.ds.res[0]
        self.crop = np.isin(self.data, DEMO_RULES["farmland_classes"])

    def window_for(self, geom):
        minx, miny, maxx, maxy = geom.bounds
        inv = ~self.transform
        c_a, r_a = inv * (minx, maxy)
        c_b, r_b = inv * (maxx, miny)
        r0, c0 = max(0, int(math.floor(r_a))), max(0, int(math.floor(c_a)))
        r1 = min(self.data.shape[0], int(math.ceil(r_b)) + 1)
        c1 = min(self.data.shape[1], int(math.ceil(c_b)) + 1)
        return r0, r1, c0, c1

    def cropland_in(self, geom_wgs):
        """(mask of cropland pixels inside geom, window, its transform, pixel areas per row)."""
        r0, r1, c0, c1 = self.window_for(geom_wgs)
        t = self.transform @ rasterio.Affine.translation(c0, r0)
        inside = features.geometry_mask([mapping(geom_wgs)], out_shape=(r1 - r0, c1 - c0),
                                        transform=t, invert=True, all_touched=False)
        mask = self.crop[r0:r1, c0:c1] & inside
        lats = t.f + (np.arange(r1 - r0) + 0.5) * t.e
        return mask, t, pixel_area_m2(lats, self.res)


# ---------------------------------------------------------------------------------------------
# 3. Generate demo areas
# ---------------------------------------------------------------------------------------------

def rng_for(psgc: str, salt: int = 0) -> np.random.Generator:
    return np.random.default_rng([DEMO_RULES["seed"], int(psgc), salt])


def pixel_centres(t, rows, cols):
    lon = t.c + (cols + 0.5) * t.a
    lat = t.f + (rows + 0.5) * t.e
    x, y = TO_UTM.transform(lon, lat)
    return np.column_stack([x, y])


def local_cropland_shape(mask, t, centre_xy, radius_m):
    """Cropland around a spot as a UTM (multi)polygon, plus pixel centres for its direction."""
    lon, lat = TO_WGS.transform(*centre_xy)
    col = int((lon - t.c) / t.a)
    row = int((lat - t.f) / t.e)
    pr = int(math.ceil(radius_m / 9.0)) + 2
    r0, r1 = max(0, row - pr), min(mask.shape[0], row + pr + 1)
    c0, c1 = max(0, col - pr), min(mask.shape[1], col + pr + 1)
    sub = mask[r0:r1, c0:c1]
    if not sub.any():
        return None, None
    st = t @ rasterio.Affine.translation(c0, r0)
    polys = [shape(g) for g, v in features.shapes(sub.astype(np.uint8), mask=sub, transform=st) if v == 1]
    crop_wgs = shapely.union_all(polys)
    rr, cc = np.nonzero(sub)
    pts = pixel_centres(st, rr, cc)
    return to_utm(crop_wgs), pts


def farm_shape(rng, centre_xy, local_pts):
    """A hand-drawn-looking four-sided plot at a spot, turned to follow the local farmland."""
    lo, hi = DEMO_RULES["target_ha"]
    area_m2 = math.exp(rng.uniform(math.log(lo), math.log(hi))) * 1e4
    aspect = rng.uniform(1.0, DEMO_RULES["max_aspect"])
    w = math.sqrt(area_m2 / aspect)
    l = w * aspect
    near = local_pts[np.hypot(*(local_pts - centre_xy).T) <= DEMO_RULES["orientation_radius_m"]]
    if len(near) >= 3:
        cov = np.cov((near - near.mean(axis=0)).T)
        vals, vecs = np.linalg.eigh(cov)
        vx, vy = vecs[:, int(np.argmax(vals))]
        angle = math.atan2(vy, vx)
    else:
        angle = rng.uniform(0, math.pi)
    angle += rng.normal(0, 0.12)
    j = DEMO_RULES["corner_jitter"] * w
    corners = []
    for u, v in [(-l / 2, -w / 2), (l / 2, -w / 2), (l / 2, w / 2), (-l / 2, w / 2)]:
        u += rng.uniform(-j, j)
        v += rng.uniform(-j, j)
        corners.append((centre_xy[0] + u * math.cos(angle) - v * math.sin(angle),
                        centre_xy[1] + u * math.sin(angle) + v * math.cos(angle)))
    return Polygon(corners)


def sample_reports(rng, levels_for_barangay):
    """Sample shared reports for one demo area's farm card (demo data only)."""
    r = rng.random()
    reports = []
    if r < DEMO_RULES["share_with_disease"]:
        first = DISEASES[int(rng.integers(len(DISEASES)))]
        chosen = [first]
        if rng.random() < DEMO_RULES["share_second_disease"]:
            others = [d for d in DISEASES if d != first]
            chosen.append(others[int(rng.integers(len(others)))])
        for d in chosen:
            reports.append({
                "disease_code": d,
                "count": int(rng.integers(1, 4)),
                "confidence": round(float(rng.uniform(0.62, 0.92)), 2),
                "days_ago": int(rng.integers(0, 7)),
                "verified_by": "auto" if rng.random() < 0.7 else "admin",
                "sample_level": levels_for_barangay[d],
            })
    elif r < DEMO_RULES["share_with_disease"] + DEMO_RULES["share_past_only"]:
        d = DISEASES[int(rng.integers(len(DISEASES)))]
        reports.append({
            "disease_code": d, "count": 1,
            "confidence": round(float(rng.uniform(0.65, 0.9)), 2),
            "days_ago": int(rng.integers(9, 27)),
            "verified_by": "auto", "sample_level": "past",
        })
    return reports


def generate_barangay(row, farmland: Farmland, accepted_global: list):
    """Coverage record and demo areas for one barangay. accepted_global: UTM shapes kept so far."""
    psgc = row["psgc"]
    inset_utm = to_utm(row.geometry).buffer(-DEMO_RULES["border_inset_m"])
    record = {"key": row["key"], "barangay": row["barangay"], "municipality": row["municipality"],
              "psgc": psgc, "barangay_km2": round(to_utm(row.geometry).area / 1e6, 2),
              "cropland_ha": 0.0, "included": False, "target": 0, "count": 0, "reason": ""}
    if inset_utm.is_empty:
        record["reason"] = "too small"
        return record, []
    inset_wgs = to_wgs(inset_utm)
    mask, t, px_area = farmland.cropland_in(inset_wgs)
    cropland_ha = float((mask.sum(axis=1) * px_area).sum() / 1e4)
    record["cropland_ha"] = round(cropland_ha, 1)
    if cropland_ha < DEMO_RULES["min_cropland_ha"]:
        record["reason"] = "little or no farmland"
        return record, []
    target = count_for(cropland_ha)
    record["included"] = True
    record["target"] = target

    # Cropland patches of at least min_patch_ha.
    labels, n = ndimage.label(mask, structure=np.ones((3, 3), bool))
    mean_px = float(px_area.mean())
    sizes = ndimage.sum_labels(np.ones_like(labels), labels, index=np.arange(1, n + 1)) * mean_px / 1e4
    keep_ids = np.nonzero(sizes >= DEMO_RULES["min_patch_ha"])[0] + 1
    patch_mask = np.isin(labels, keep_ids)
    rr, cc = np.nonzero(patch_mask)
    if len(rr) == 0:
        record["included"] = False
        record["reason"] = "no cropland patch of at least %.0f ha" % DEMO_RULES["min_patch_ha"]
        return record, []

    rng = rng_for(psgc)
    take = min(len(rr), DEMO_RULES["candidates_per_barangay"])
    idx = np.sort(rng.choice(len(rr), size=take, replace=False))
    cand = pixel_centres(t, rr[idx], cc[idx])
    alive = np.ones(len(cand), bool)

    brgy_area = to_utm(row.geometry).area
    spacings = [max(DEMO_RULES["min_spacing_m"], DEMO_RULES["spacing_factor"] * math.sqrt(brgy_area / target)),
                DEMO_RULES["min_spacing_m"]]
    kept = []
    for spacing in spacings:
        if len(kept) >= target:
            break
        attempts = 0
        while len(kept) < target and attempts < DEMO_RULES["max_attempts"] and alive.any():
            attempts += 1
            if kept:
                centres = np.array([k["centre"] for k in kept])
                d = np.min(np.hypot(cand[:, None, 0] - centres[None, :, 0], cand[:, None, 1] - centres[None, :, 1]), axis=1)
                d[~alive] = -1
                i = int(np.argmax(d))
                if d[i] < spacing:
                    break
            else:
                med = np.median(cand[alive], axis=0)
                d = np.hypot(*(cand - med).T)
                d[~alive] = np.inf
                i = int(np.argmin(d))
            alive[i] = False
            centre = cand[i]
            crop_utm, local_pts = local_cropland_shape(patch_mask, t, centre, 220)
            if crop_utm is None:
                continue
            raw = farm_shape(rng, centre, local_pts)
            smooth = crop_utm.buffer(DEMO_RULES["smooth_m"]).buffer(-DEMO_RULES["smooth_m"])
            trimmed = raw.intersection(smooth).intersection(inset_utm)
            if trimmed.is_empty:
                continue
            if trimmed.geom_type != "Polygon":
                parts = [g for g in getattr(trimmed, "geoms", []) if g.geom_type == "Polygon"]
                if not parts:
                    continue
                trimmed = max(parts, key=lambda g: g.area)
            trimmed = Polygon(trimmed.exterior).simplify(DEMO_RULES["simplify_m"], preserve_topology=True)
            if not trimmed.is_valid or trimmed.is_empty:
                continue
            area = trimmed.area
            if area < DEMO_RULES["min_keep_ha"] * 1e4 or area < DEMO_RULES["min_keep_share"] * raw.area:
                continue
            crop_share = trimmed.intersection(crop_utm).area / area
            if crop_share < DEMO_RULES["min_crop_share"]:
                continue
            if not trimmed.within(inset_utm.buffer(0.5)):
                continue
            gap = DEMO_RULES["min_gap_m"]
            if any(trimmed.distance(o) < gap for o in accepted_global + [k["utm"] for k in kept]
                   if o.centroid.distance(trimmed.centroid) < 5000):
                continue
            kept.append({"utm": trimmed, "centre": np.array(trimmed.centroid.coords[0]), "crop_share": crop_share})

    if len(kept) < DEMO_RULES["min_count"]:
        record["included"] = False
        record["reason"] = f"could not fit {DEMO_RULES['min_count']} areas on its cropland"
        return record, []

    # Sample outbreak level per disease in this barangay (demo reports only).
    lv_rng = rng_for(psgc, 1)
    names = list(DEMO_RULES["sample_level_weights"].keys())
    weights = np.array(list(DEMO_RULES["sample_level_weights"].values()), float)
    levels = {d: names[int(lv_rng.choice(len(names), p=weights / weights.sum()))] for d in DISEASES}
    rep_rng = rng_for(psgc, 2)

    # Stable order: west to east, then north to south.
    kept.sort(key=lambda k: (round(k["centre"][0], 1), -round(k["centre"][1], 1)))
    areas = []
    for n_, k in enumerate(kept, start=1):
        wgs = orient(to_wgs(k["utm"]), 1.0)
        areas.append({
            "id": f"{psgc}-{n_:02d}",
            "barangay": row["barangay"],
            "municipality": row["municipality"],
            "kind": "simulated",
            "purpose": "demo",
            "area_ha": round(k["utm"].area / 1e4, 2),
            "crop_pct": int(round(k["crop_share"] * 100)),
            "version": DEMO_RULES["version"],
            "reports": sample_reports(rep_rng, levels),
            "dist_border_m": round(float(k["utm"].distance(to_utm(row.geometry).exterior)), 1),
            "geometry": wgs,
            "utm": k["utm"],
        })
    record["count"] = len(areas)
    return record, areas


def generate(brgy: gpd.GeoDataFrame, farmland: Farmland, only: set[str] | None = None):
    coverage, areas, accepted = [], [], []
    for _, row in brgy.iterrows():
        if only and row["key"] not in only:
            continue
        rec, made = generate_barangay(row, farmland, accepted)
        coverage.append(rec)
        areas.extend(made)
        accepted.extend(a["utm"] for a in made)
    return coverage, areas


# ---------------------------------------------------------------------------------------------
# 4. Export
# ---------------------------------------------------------------------------------------------

def round_coords(geom, nd=6):
    return [[[round(x, nd), round(y, nd)] for x, y in geom.exterior.coords]]


def geojson_text(areas) -> str:
    """Deterministic, compact GeoJSON (master copy for QGIS; the maps read the Convex table)."""
    feats = []
    for a in sorted(areas, key=lambda a: a["id"]):
        props = {k: a[k] for k in ["id", "barangay", "municipality", "kind", "purpose", "area_ha",
                                   "crop_pct", "version", "reports"]}
        feats.append({"type": "Feature", "properties": props,
                      "geometry": {"type": "Polygon", "coordinates": round_coords(a["geometry"])}})
    doc = {"type": "FeatureCollection",
           "attribution": "Simulated demo farm areas (CornGuard D-13). Placement uses ESA WorldCover 2021 "
                          "(CC BY 4.0); boundaries NAMRIA/PSA (OCHA COD-AB).",
           "features": feats}
    return json.dumps(doc, ensure_ascii=False, separators=(",", ":")) + "\n"


def convex_jsonl(areas) -> str:
    """One `demoFarmAreas` document per line, for `npx convex import` (schema: backend/convex/schema.ts)."""
    lines = []
    for a in sorted(areas, key=lambda a: a["id"]):
        c = a["geometry"].representative_point()
        doc = {
            "areaId": a["id"], "barangay": a["barangay"], "municipality": a["municipality"],
            "province": "Bukidnon", "kind": a["kind"], "version": a["version"],
            "areaHa": a["area_ha"], "cropPct": a["crop_pct"],
            "centerLat": round(c.y, 6), "centerLng": round(c.x, 6),
            "coordinates": round_coords(a["geometry"]),
            "reports": [{"diseaseCode": r["disease_code"], "count": r["count"], "confidence": r["confidence"],
                         "daysAgo": r["days_ago"], "verifiedBy": r["verified_by"],
                         "sampleLevel": r["sample_level"]} for r in a["reports"]],
        }
        lines.append(json.dumps(doc, ensure_ascii=False, separators=(",", ":")))
    return "\n".join(lines) + "\n"


def write_outputs(brgy, coverage, areas, inputs):
    OUT.mkdir(exist_ok=True)
    text = geojson_text(areas)
    (OUT / ASSET_NAME).write_text(text, encoding="utf-8", newline="\n")
    (OUT / CONVEX_IMPORT).write_text(convex_jsonl(areas), encoding="utf-8", newline="\n")

    cov = pd.DataFrame(coverage)
    cov.drop(columns=["key"]).to_csv(OUT / "barangay-coverage.csv", index=False, lineterminator="\n")

    gpkg = OUT / "bukidnon-demo-farm-areas.gpkg"
    if gpkg.exists():
        gpkg.unlink()
    today = date.today().isoformat()
    fa = gpd.GeoDataFrame([{
        "id": a["id"], "barangay": a["barangay"], "municipality": a["municipality"], "kind": a["kind"],
        "purpose": a["purpose"], "area_ha": a["area_ha"], "crop_pct": a["crop_pct"], "version": a["version"],
        "dist_border_m": a["dist_border_m"], "seed": DEMO_RULES["seed"], "created_at": today,
        "method": "docs/DEMO_FARM_AREA_METHOD.md", "reports_json": json.dumps(a["reports"]),
        "geometry": a["geometry"]} for a in sorted(areas, key=lambda a: a["id"])], crs="EPSG:4326")
    fa.to_file(gpkg, layer="demo_farm_areas", driver="GPKG")
    bc = brgy[["key", "geometry"]].merge(cov, on="key", how="left").drop(columns=["key"])
    gpd.GeoDataFrame(bc, geometry="geometry", crs="EPSG:4326").to_file(gpkg, layer="barangay_coverage", driver="GPKG")
    province = gpd.GeoDataFrame([{"name": "Bukidnon", "source": "NAMRIA/PSA (OCHA COD-AB), 464 barangays merged",
                                  "geometry": shapely.union_all(brgy.geometry.values)}], crs="EPSG:4326")
    province.to_file(gpkg, layer="province", driver="GPKG")
    meta = pd.DataFrame([{"key": k, "value": json.dumps(v, ensure_ascii=False)} for k, v in
                         {**inputs, "rules": DEMO_RULES, "created_at": today}.items()])
    pyogrio.write_dataframe(meta, gpkg, layer="run_metadata", driver="GPKG")

    (OUT / "REPORT.md").write_text(report_text(coverage, areas, inputs), encoding="utf-8", newline="\n")
    return text


def report_text(coverage, areas, inputs) -> str:
    cov = pd.DataFrame(coverage)
    inc = cov[cov["included"]]
    exc = cov[~cov["included"]].sort_values(["municipality", "barangay"])
    with_rep = sum(1 for a in areas if any(r["sample_level"] != "past" for r in a["reports"]))
    lines = [
        "# Demo farm areas: generator report",
        "",
        "Made-up demonstration polygons (D-13). **Not real farms.** Method: `docs/DEMO_FARM_AREA_METHOD.md`.",
        "Generated by `gis/demo-farm-areas/build_demo_farm_areas.py`; all values in `rules.py`.",
        "",
        "## Summary",
        "",
        f"- Barangays: **{len(cov)}**; included (have farmland): **{len(inc)}**; left out: **{len(exc)}**",
        f"- Demo farm areas: **{len(areas)}** (3: {int((inc['count'] == 3).sum())} barangays, "
        f"4: {int((inc['count'] == 4).sum())}, 5: {int((inc['count'] == 5).sum())})",
        f"- Included barangays that got fewer areas than their target: {int((inc['count'] < inc['target']).sum())}",
        f"- Area per demo farm: median {np.median([a['area_ha'] for a in areas]):.2f} ha, "
        f"range {min(a['area_ha'] for a in areas):.2f}–{max(a['area_ha'] for a in areas):.2f} ha",
        f"- Cropland under each area: median {int(np.median([a['crop_pct'] for a in areas]))}%, "
        f"minimum {min(a['crop_pct'] for a in areas)}%",
        f"- Demo areas with a sample disease report (last 7 days): {with_rep}",
        f"- Farmland in Bukidnon (WorldCover 2021 classes {DEMO_RULES['farmland_classes']}, inside barangays, "
        f"30 m in from borders): {cov['cropland_ha'].sum():,.0f} ha",
        "",
        "## By municipality",
        "",
        "| Municipality | Barangays | Included | Left out | Demo areas | Cropland (ha) |",
        "|---|---:|---:|---:|---:|---:|",
    ]
    for m, g in cov.groupby("municipality"):
        lines.append(f"| {m} | {len(g)} | {int(g['included'].sum())} | {int((~g['included']).sum())} | "
                     f"{int(g['count'].sum())} | {g['cropland_ha'].sum():,.0f} |")
    lines += ["", "## Left out (little or no farmland)", "",
              "| Barangay | Municipality | Size (km²) | Cropland (ha) | Reason |", "|---|---|---:|---:|---|"]
    for _, r in exc.iterrows():
        lines.append(f"| {r['barangay']} | {r['municipality']} | {r['barangay_km2']} | {r['cropland_ha']} | {r['reason']} |")
    lines += ["", "## Parameters (`rules.py`)", "", "```json", json.dumps(DEMO_RULES, indent=2, default=str), "```",
              "", "## Inputs", ""]
    for k, v in inputs.items():
        lines.append(f"- **{k}:** {json.dumps(v, ensure_ascii=False)}")
    lines.append("")
    return "\n".join(lines)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    args = ap.parse_args(argv)

    brgy = join_psgc(load_barangays())
    wc_path = ensure_worldcover(brgy.total_bounds)
    farmland = Farmland(wc_path)
    inputs = {
        "barangays": {"file": "admin-web/src/assets/bukidnon-barangays.json", "sha256": sha256(BARANGAYS),
                      "source": "NAMRIA/PSA (OCHA COD-AB) via faeldon/philippines-json-maps v1.1.1"},
        "psgc_source": {"url": FAELDON_URL, "sha256": FAELDON_SHA256},
        "worldcover": {"url": WORLDCOVER_URL, "window_cache_sha256": sha256(wc_path),
                       "licence": "CC BY 4.0",
                       "attribution": "© ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data "
                                      "(2021) processed by ESA WorldCover consortium"},
    }
    try:
        inputs["worldcover"].update(worldcover_meta())
    except Exception as e:  # offline re-runs still work from the cache
        inputs["worldcover"]["remote_check"] = f"skipped: {e.__class__.__name__}"
    coverage, areas = generate(brgy, farmland)
    text = write_outputs(brgy, coverage, areas, {k: v for k, v in inputs.items()})
    inc = sum(1 for c in coverage if c["included"])
    print(f"{inc} of {len(coverage)} barangays included, {len(areas)} demo farm areas, "
          f"GeoJSON {len(text.encode()) / 1024:.0f} KB, sha256 {hashlib.sha256(text.encode()).hexdigest()[:12]}")
    print("Report:", OUT / "REPORT.md")
    print("Convex import:", OUT / CONVEX_IMPORT)


if __name__ == "__main__":
    sys.exit(main())
