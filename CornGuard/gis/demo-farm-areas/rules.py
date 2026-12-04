"""
Every tunable value of the demo farm-area generator, in one place (same idea as OUTBREAK_RULES in
backend/convex/lib/outbreakRules.ts).

DEVELOPMENT VALUES for a demonstration layer, proposed in decision gate D-13
(claude/03_SOURCE_ALIGNMENT_AND_DECISION_GATES.md). Method: docs/DEMO_FARM_AREA_METHOD.md.
Change them here only, then re-run the generator and re-check out/REPORT.md.
"""

DEMO_RULES = {
    # Generator version, written into every feature.
    "version": "demo-farm-areas-v1",
    # Fixed seed: the same inputs always give the same file.
    "seed": 20261204,
    # ESA WorldCover 2021 classes counted as farmland (legend in the tile's own metadata:
    # 10 tree cover, 20 shrubland, 30 grassland, 40 cropland, 50 built-up, 80 water).
    # [40, 30] = cropland + grassland (chosen at gate G1, 2026-12-04), since WorldCover often labels
    # upland and fallow corn as grassland: 446 included, 18 left out, but some areas may sit on cattle
    # pasture. [40] = cropland only left out 109 (incl. most of Damulog, Kibawe, Kitaotao, Malitbog).
    "farmland_classes": [40, 30],
    # Stay this far inside each barangay's border (metres).
    "border_inset_m": 30,
    # A barangay is included only with at least this much cropland (hectares).
    "min_cropland_ha": 25,
    # Areas per included barangay by its cropland: under 200 ha -> 3, under 1,000 ha -> 4, else 5.
    "count_steps": [(200, 3), (1000, 4)],
    "max_count": 5,
    "min_count": 3,
    # Cropland patches smaller than this (hectares) are not used as spots.
    "min_patch_ha": 1.0,
    # Spots: farthest-point sampling, at least this far apart (metres, centre to centre)...
    "min_spacing_m": 300,
    # ...and first trying a wider spacing based on barangay size: factor * sqrt(barangay area / count).
    "spacing_factor": 0.25,
    # Candidate cropland pixels sampled per barangay for choosing spots.
    "candidates_per_barangay": 800,
    # Shape: target area drawn log-uniformly in this range (hectares), aspect ratio 1:1 to 1:max.
    "target_ha": (0.5, 3.0),
    "max_aspect": 3.0,
    # Corner jitter, as a share of the plot's shorter side.
    "corner_jitter": 0.09,
    # Local farmland direction: cropland pixels within this radius (metres) of the spot.
    "orientation_radius_m": 150,
    # Smoothing of the cropland outline before trimming (metres), and final simplification.
    "smooth_m": 6,
    "simplify_m": 2,
    # A shape is kept only if: at least this big (hectares)...
    "min_keep_ha": 0.3,
    # ...keeps at least this share of its untrimmed area (stays farm-like)...
    "min_keep_share": 0.5,
    # ...has at least this share of cropland under it...
    "min_crop_share": 0.70,
    # ...and keeps at least this gap from every other demo area (metres).
    "min_gap_m": 30,
    # Spot attempts per barangay before giving up.
    "max_attempts": 80,
    # Sample shared reports for the farm card (demo only).
    "share_with_disease": 0.45,   # share of areas with a disease shared in the last 7 days
    "share_second_disease": 0.3,  # of those, share with a second disease
    "share_past_only": 0.10,      # share of areas with only a report from 2-4 weeks ago
    # Sample outbreak level of a disease in a barangay (weights), used only for demo reports.
    "sample_level_weights": {"mild": 0.55, "moderate": 0.2, "review": 0.1, "severe": 0.15},
}

DISEASES = ["northern_leaf_blight", "common_rust", "gray_leaf_spot"]


def count_for(cropland_ha: float) -> int:
    """Demo areas for a barangay with this much cropland."""
    for limit, n in DEMO_RULES["count_steps"]:
        if cropland_ha < limit:
            return n
    return DEMO_RULES["max_count"]
