#!/usr/bin/env python3
"""
Extracts all Hungarian public transit stops (local & intercity bus, rail/HÉV,
tram, metro, trolley) PLUS their route line numbers (ref) and directions (to)
from a Geofabrik hungary-latest.osm.pbf extract into a deterministic, compact
gzipped TSV asset for Stop Alert.

Also merges duplicate rail station/platform nodes within ~250 m into a single
station pin while keeping bus/tram/trolley stops per-platform so chaotic hubs
(e.g. Újpest-központ) clearly show which lines depart from each stop.

Output columns (TSV, UTF-8, gzipped with mtime=0):
    lat\tlon\ttype\tname\troutes
where `routes` is pipe-separated `line>destination` pairs (e.g. `30>Káposztásmegyer|104>Dunakeszi`).
"""

import argparse
import gzip
import math
import os
import re
import tempfile
import urllib.request
from pathlib import Path

import osmium

GEOFABRIK_HU_URL = "https://download.geofabrik.de/europe/hungary-latest.osm.pbf"
HU_MIN_LAT, HU_MAX_LAT = 45.737, 48.585
HU_MIN_LON, HU_MAX_LON = 16.113, 22.897

TRANSIT_ROUTES = {"bus", "tram", "subway", "train", "trolleybus", "light_rail"}
STOP_MEMBER_ROLES = {
    "",
    "stop",
    "stop_entry_only",
    "stop_exit_only",
    "platform",
    "platform_entry_only",
    "platform_exit_only",
}
MAX_ROUTES_PER_STOP = 14


def clean_field(value: str | None) -> str:
    if not value:
        return ""
    cleaned = " ".join(
        value.replace("\t", " ")
        .replace("\r", " ")
        .replace("\n", " ")
        .replace("|", "/")
        .replace(">", "-")
        .split()
    )
    return cleaned.strip()


def classify_stop(tags) -> tuple[str, bool] | None:
    """Returns (type_code, is_primary_station) or None."""
    railway = tags.get("railway")
    highway = tags.get("highway")
    amenity = tags.get("amenity")
    pt = tags.get("public_transport")

    if railway == "subway_entrance" or tags.get("subway") == "yes":
        return ("M", railway == "station")
    if railway == "tram_stop" or tags.get("tram") == "yes":
        return ("T", False)
    if railway in ("station", "halt", "stop") or tags.get("train") == "yes" or tags.get("light_rail") == "yes":
        return ("R", railway == "station")
    if tags.get("trolleybus") == "yes":
        return ("O", False)
    if highway == "bus_stop" or amenity == "bus_station" or tags.get("bus") == "yes":
        return ("B", amenity == "bus_station")
    if pt in ("stop_position", "platform"):
        return ("B", False)
    return None


def natural_route_sort_key(pair: tuple[str, str]):
    ref, dest = pair
    m = re.match(r"^([A-Za-z]*)(\d+)(.*)$", ref)
    if m:
        return (0 if not m.group(1) else 1, m.group(1).lower(), int(m.group(2)), m.group(3).lower(), dest.lower())
    return (2, ref.lower(), 0, "", dest.lower())


class NodeCollector(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        # node_id -> [type, lat, lon, name, is_primary]
        self.nodes: dict[int, tuple[str, float, float, str, bool]] = {}

    def node(self, n):
        if not n.location.valid() or not n.tags:
            return
        name = clean_field(n.tags.get("name"))
        if not name:
            return
        classified = classify_stop(n.tags)
        if classified is None:
            return
        lat = n.location.lat
        lon = n.location.lon
        if not (HU_MIN_LAT <= lat <= HU_MAX_LAT and HU_MIN_LON <= lon <= HU_MAX_LON):
            return
        stop_type, is_primary = classified
        self.nodes[n.id] = (stop_type, round(lat, 5), round(lon, 5), name, is_primary)


class RouteCollector(osmium.SimpleHandler):
    def __init__(self, known_node_ids: set[int]):
        super().__init__()
        self.known_node_ids = known_node_ids
        # node_id -> set of (ref, to)
        self.node_routes: dict[int, set[tuple[str, str]]] = {}

    def relation(self, r):
        if not r.tags or r.tags.get("type") != "route":
            return
        route_type = r.tags.get("route")
        if route_type not in TRANSIT_ROUTES:
            return
        ref = clean_field(r.tags.get("ref"))
        if not ref or len(ref) > 16:
            return

        dest = clean_field(r.tags.get("to"))
        if not dest:
            # Fallback: extract trailing destination from `name` like "Bus 30: Keleti => Káposztásmegyer"
            rel_name = clean_field(r.tags.get("name"))
            for sep in (" => ", " -> ", " → ", " - "):
                if sep in rel_name:
                    candidate = rel_name.rsplit(sep, 1)[-1].strip()
                    if 2 <= len(candidate) <= 48:
                        dest = candidate
                        break
        if len(dest) > 48:
            dest = dest[:45].rstrip() + "…"

        pair = (ref, dest)
        for m in r.members:
            if m.type == "n" and m.ref in self.known_node_ids and m.role in STOP_MEMBER_ROLES:
                self.node_routes.setdefault(m.ref, set()).add(pair)


def approx_dist_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    dlat = (lat2 - lat1) * 111_320.0
    dlon = (lon2 - lon1) * 111_320.0 * math.cos(math.radians((lat1 + lat2) * 0.5))
    return math.hypot(dlat, dlon)


def merge_and_dedup(
    nodes: dict[int, tuple[str, float, float, str, bool]],
    node_routes: dict[int, set[tuple[str, str]]],
) -> list[tuple[str, float, float, str, str]]:
    rail_items = []
    other_items = []

    for nid, (stop_type, lat, lon, name, is_primary) in nodes.items():
        routes = node_routes.get(nid, set())
        if stop_type == "R":
            rail_items.append((nid, lat, lon, name, is_primary, set(routes)))
        else:
            other_items.append((stop_type, lat, lon, name, is_primary, set(routes)))

    # 1. Merge RAIL station/platform nodes within ~280m into a single clean station pin
    # Prefer primary railway=station nodes first so they act as cluster anchors
    rail_items.sort(key=lambda x: (not x[4], x[3].casefold(), x[1], x[2]))
    rail_clusters: list[dict] = []
    for _, lat, lon, name, is_primary, routes in rail_items:
        matched = None
        for cluster in rail_clusters:
            if approx_dist_m(lat, lon, cluster["lat"], cluster["lon"]) <= 280.0:
                matched = cluster
                break
        if matched is not None:
            matched["routes"].update(routes)
            if is_primary and not matched["is_primary"]:
                matched["lat"] = lat
                matched["lon"] = lon
                matched["name"] = name
                matched["is_primary"] = True
        else:
            rail_clusters.append(
                {
                    "lat": lat,
                    "lon": lon,
                    "name": name,
                    "is_primary": is_primary,
                    "routes": set(routes),
                }
            )

    final_rows: list[tuple[str, float, float, str, str]] = []

    def format_routes(route_set: set[tuple[str, str]]) -> str:
        if not route_set:
            return ""
        # Deduplicate same ref+dest; if ref exists both with and without dest, keep the one with dest
        by_ref: dict[str, set[str]] = {}
        for ref, dest in route_set:
            by_ref.setdefault(ref, set()).add(dest)
        cleaned: list[tuple[str, str]] = []
        for ref, dests in by_ref.items():
            non_empty = sorted(d for d in dests if d)
            if non_empty:
                for d in non_empty[:2]:
                    cleaned.append((ref, d))
            else:
                cleaned.append((ref, ""))
        cleaned.sort(key=natural_route_sort_key)
        parts = [f"{r}>{d}" if d else r for r, d in cleaned[:MAX_ROUTES_PER_STOP]]
        return "|".join(parts)

    for c in rail_clusters:
        final_rows.append(("R", c["lat"], c["lon"], c["name"], format_routes(c["routes"])))

    # 2. Deduplicate non-rail stops only when very close (~20m) with same name+type, merging their routes
    other_buckets: dict[tuple[str, str, int, int], dict] = {}
    for stop_type, lat, lon, name, is_primary, routes in other_items:
        key = (name.casefold(), stop_type, int(lat * 4500), int(lon * 4500))
        existing = other_buckets.get(key)
        if existing is not None:
            existing["routes"].update(routes)
            if is_primary and not existing["is_primary"]:
                existing["lat"] = lat
                existing["lon"] = lon
                existing["is_primary"] = True
        else:
            other_buckets[key] = {
                "type": stop_type,
                "lat": lat,
                "lon": lon,
                "name": name,
                "is_primary": is_primary,
                "routes": set(routes),
            }

    for item in other_buckets.values():
        final_rows.append((item["type"], item["lat"], item["lon"], item["name"], format_routes(item["routes"])))

    final_rows.sort(key=lambda r: (r[0], r[1], r[2], r[3], r[4]))
    return final_rows


def download_pbf(dest: Path) -> None:
    print(f"Downloading {GEOFABRIK_HU_URL} -> {dest}")
    req = urllib.request.Request(
        GEOFABRIK_HU_URL,
        headers={"User-Agent": "StopAlert-DatasetBuilder/1.0 (+https://github.com/kicsirigo/stop-alert)"},
    )
    with urllib.request.urlopen(req, timeout=180) as resp, open(dest, "wb") as out:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            out.write(chunk)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--pbf", type=Path, default=None, help="Path to existing hungary-latest.osm.pbf")
    parser.add_argument(
        "--out",
        type=Path,
        default=Path("app/src/main/assets/hu_transit_stops.bin"),
        help="Output gzipped TSV path",
    )
    args = parser.parse_args()

    tmp_dir = None
    pbf_path = args.pbf
    if pbf_path is None:
        tmp_dir = tempfile.TemporaryDirectory()
        pbf_path = Path(tmp_dir.name) / "hungary-latest.osm.pbf"
        download_pbf(pbf_path)

    try:
        print(f"Pass 1 (nodes): {pbf_path}")
        node_collector = NodeCollector()
        node_collector.apply_file(str(pbf_path), locations=False)
        print(f"  Collected {len(node_collector.nodes)} raw stop nodes")

        print(f"Pass 2 (route relations): {pbf_path}")
        route_collector = RouteCollector(set(node_collector.nodes.keys()))
        route_collector.apply_file(str(pbf_path), locations=False)
        print(f"  Attached routes to {len(route_collector.node_routes)} stop nodes")

        final_rows = merge_and_dedup(node_collector.nodes, route_collector.node_routes)

        args.out.parent.mkdir(parents=True, exist_ok=True)
        with open(args.out, "wb") as raw_f:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw_f, mtime=0) as gz:
                for stop_type, lat, lon, name, routes in final_rows:
                    line = f"{lat:.5f}\t{lon:.5f}\t{stop_type}\t{name}\t{routes}\n"
                    gz.write(line.encode("utf-8"))

        counts = {}
        with_routes = 0
        for stop_type, _, _, _, routes in final_rows:
            counts[stop_type] = counts.get(stop_type, 0) + 1
            if routes:
                with_routes += 1
        size_kb = os.path.getsize(args.out) / 1024.0
        print(
            f"Wrote {len(final_rows)} stops ({counts}, {with_routes} with route info) -> {args.out} ({size_kb:.1f} KB)"
        )
    finally:
        if tmp_dir is not None:
            tmp_dir.cleanup()


if __name__ == "__main__":
    main()
