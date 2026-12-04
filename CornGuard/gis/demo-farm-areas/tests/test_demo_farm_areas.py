"""
Checks on the generated demo farm areas (D-13). Run after the generator:

    .venv/Scripts/python -m pytest tests -q
"""

import csv
import json
import sys
from collections import Counter
from pathlib import Path

import pytest
import shapely
from shapely.geometry import shape

HERE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(HERE))

import build_demo_farm_areas as gen  # noqa: E402
from rules import DEMO_RULES  # noqa: E402

OUT_GEOJSON = gen.OUT / gen.ASSET_NAME
COVERAGE = gen.OUT / "barangay-coverage.csv"

pytestmark = pytest.mark.skipif(not OUT_GEOJSON.exists(), reason="run build_demo_farm_areas.py first")


@pytest.fixture(scope="module")
def areas():
    return json.loads(OUT_GEOJSON.read_text(encoding="utf-8"))["features"]


@pytest.fixture(scope="module")
def coverage():
    with open(COVERAGE, encoding="utf-8") as f:
        return list(csv.DictReader(f))


@pytest.fixture(scope="module")
def barangays():
    doc = json.loads(gen.BARANGAYS.read_text(encoding="utf-8"))
    return {f"{f['properties']['barangay']}||{f['properties']['municipality']}": shapely.make_valid(shape(f["geometry"]))
            for f in doc["features"]}


def test_ids_unique_and_labelled(areas):
    ids = [a["properties"]["id"] for a in areas]
    assert len(ids) == len(set(ids))
    for a in areas:
        p = a["properties"]
        assert p["kind"] == "simulated" and p["purpose"] == "demo"
        assert p["version"] == DEMO_RULES["version"]


def test_each_area_inside_its_barangay(areas, barangays):
    for a in areas:
        p = a["properties"]
        poly = shape(a["geometry"])
        assert poly.is_valid
        assert poly.within(barangays[f"{p['barangay']}||{p['municipality']}"]), p["id"]


def test_no_overlaps_and_gap(areas):
    utm = [gen.to_utm(shape(a["geometry"])) for a in areas]
    tree = shapely.STRtree(utm)
    for i, g in enumerate(utm):
        for j in tree.query(g.buffer(DEMO_RULES["min_gap_m"] - 1), predicate="intersects"):
            if j != i:
                pytest.fail(f"{areas[i]['properties']['id']} is within {DEMO_RULES['min_gap_m']} m of "
                            f"{areas[int(j)]['properties']['id']}")


def test_sizes_and_cropland(areas):
    for a in areas:
        p = a["properties"]
        assert DEMO_RULES["min_keep_ha"] - 0.01 <= p["area_ha"] <= DEMO_RULES["target_ha"][1] * 1.3, p["id"]
        assert p["crop_pct"] >= DEMO_RULES["min_crop_share"] * 100 - 0.5, p["id"]


def test_counts_match_coverage(areas, coverage):
    per = Counter(f"{a['properties']['barangay']}||{a['properties']['municipality']}" for a in areas)
    assert len(coverage) == 464
    for c in coverage:
        key = f"{c['barangay']}||{c['municipality']}"
        if c["included"] == "True":
            assert DEMO_RULES["min_count"] <= per[key] <= DEMO_RULES["max_count"], key
            assert float(c["cropland_ha"]) >= DEMO_RULES["min_cropland_ha"]
        else:
            assert per[key] == 0, key
            assert c["reason"], key


def test_sample_reports_shape(areas):
    for a in areas:
        for r in a["properties"]["reports"]:
            assert r["disease_code"] in ("northern_leaf_blight", "common_rust", "gray_leaf_spot")
            assert r["sample_level"] in ("mild", "moderate", "severe", "review", "past")
            assert 0 < r["confidence"] < 1 and r["count"] >= 1


def test_convex_import_matches_geojson(areas):
    docs = [json.loads(line) for line in (gen.OUT / gen.CONVEX_IMPORT).read_text(encoding="utf-8").splitlines()]
    assert [d["areaId"] for d in docs] == [a["properties"]["id"] for a in areas]
    for d, a in zip(docs, areas):
        assert d["kind"] == "simulated" and d["province"] == "Bukidnon"
        assert d["coordinates"] == a["geometry"]["coordinates"]
        assert len(d["reports"]) == len(a["properties"]["reports"])
        # The centre point is used for impact-zone distances; it must lie inside the area.
        assert shape(a["geometry"]).buffer(1e-6).contains(shapely.Point(d["centerLng"], d["centerLat"]))


@pytest.mark.skipif(not gen.WORLDCOVER_CACHE.exists(), reason="WorldCover window not cached")
def test_deterministic():
    brgy = gen.join_psgc(gen.load_barangays())
    farmland = gen.Farmland(gen.WORLDCOVER_CACHE)
    sample = set(brgy["key"].iloc[[0, 120, 300]])
    runs = [gen.geojson_text(gen.generate(brgy, farmland, only=sample)[1]) for _ in range(2)]
    assert runs[0] == runs[1]
    assert json.loads(runs[0])["features"], "sample barangays produced no areas"
