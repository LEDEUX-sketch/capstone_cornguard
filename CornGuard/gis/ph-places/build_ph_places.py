"""Builds android/app/src/main/assets/geo/ph-places.txt: every barangay in the Philippines with its
municipality/city and province, for the area fields' type-ahead list (location/PhPlaces.kt).

Input: a folder with the PSGC API's barangays.json, cities.json, municipalities.json and
provinces.json (https://psgc.gitlab.io/api/<name>.json; Philippine Standard Geographic Code, PSA).
Bukidnon's rows come from the bundled boundary file instead, so a picked Bukidnon barangay has the
exact names the outbreak map and alerts match on.

Output format (UTF-8, one item per line):
    P<TAB>province
    M<TAB>municipality or city   (in the province above)
    barangay                     (in the municipality above)

Usage: python -I build_ph_places.py <psgc-folder>
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BUKIDNON_GEOJSON = ROOT / "android/app/src/main/assets/geo/bukidnon-barangays.json"
OUT = ROOT / "android/app/src/main/assets/geo/ph-places.txt"

NCR_REGION = "130000000"
# Independent cities with no province in the PSGC: the province they lie in.
PROVINCE_OF_INDEPENDENT_CITY = {
    "City of Isabela": "Basilan",
    "City of Cotabato": "Maguindanao del Norte",
}


def load(folder: Path, name: str):
    return json.loads((folder / f"{name}.json").read_text(encoding="utf-8"))


def main(folder: Path) -> None:
    provinces = {p["code"]: p["name"] for p in load(folder, "provinces")}
    towns = {}
    for t in load(folder, "cities") + load(folder, "municipalities"):
        if t["provinceCode"]:
            province = provinces[t["provinceCode"]]
        elif t["regionCode"] == NCR_REGION:
            province = "Metro Manila"
        else:
            province = PROVINCE_OF_INDEPENDENT_CITY[t["name"]]
        towns[t["code"]] = (t["name"], province)

    tree: dict[str, dict[str, set[str]]] = {}
    for b in load(folder, "barangays"):
        town, province = towns[b["cityCode"] or b["municipalityCode"]]
        if province == "Bukidnon":
            continue
        tree.setdefault(province, {}).setdefault(town, set()).add(b["name"].strip())

    geo = json.loads(BUKIDNON_GEOJSON.read_text(encoding="utf-8"))
    for f in geo["features"]:
        p = f["properties"]
        tree.setdefault("Bukidnon", {}).setdefault(p["municipality"], set()).add(p["barangay"])

    lines = []
    count = 0
    for province in sorted(tree):
        lines.append(f"P\t{province}")
        for town in sorted(tree[province]):
            lines.append(f"M\t{town}")
            for barangay in sorted(tree[province][town]):
                lines.append(barangay)
                count += 1
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    towns_count = sum(len(t) for t in tree.values())
    print(f"{OUT}: {len(tree)} provinces, {towns_count} towns, {count} barangays")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
