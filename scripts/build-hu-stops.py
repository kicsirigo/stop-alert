#!/usr/bin/env python3
"""
Extracts all Hungarian public transit stops (local & intercity bus, rail, HÉV,
tram, metro, trolley) PLUS their route line numbers (ref), directions (to),
official Metro/HÉV line colors, and Metro/HÉV route polylines from Geofabrik's
hungary-latest.osm.pbf into two deterministic, compact gzipped assets:

1) app/src/main/assets/hu_transit_stops.bin (gzipped 6-column TSV):
   lat\tlon\ttype\tname\troutes\tcolor
2) app/src/main/assets/hu_transit_lines.bin (gzipped GeoJSON FeatureCollection):
   M1-M4 and H5-H9 LineStrings with `line` and `color` properties.
"""

import argparse
import gzip
import json
import math
import os
import re
import shutil
import subprocess
import tempfile
import time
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

METRO_LINE_COLORS = {
    "M1": "#FFD800",
    "M2": "#E41F18",
    "M3": "#005CA5",
    "M4": "#4CA22F",
}

HEV_LINE_COLORS = {
    "H5": "#821066",
    "H6": "#824B00",
    "H7": "#EE7203",
    "H8": "#ED6EA7",
    "H9": "#ED6EA7",
}

HIGHLIGHT_LINE_COLORS = {**METRO_LINE_COLORS, **HEV_LINE_COLORS}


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
    if tags.get("light_rail") == "yes":
        return ("H", railway == "station")
    if railway == "tram_stop" or tags.get("tram") == "yes":
        return ("T", False)
    if railway in ("station", "halt", "stop") or tags.get("train") == "yes":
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


def approx_dist_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    dlat = (lat2 - lat1) * 111_320.0
    dlon = (lon2 - lon1) * 111_320.0 * math.cos(math.radians((lat1 + lat2) * 0.5))
    return math.hypot(dlat, dlon)


class NodeCollector(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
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
        self.node_routes: dict[int, set[tuple[str, str]]] = {}
        self.node_metro_lines: dict[int, set[str]] = {}
        self.node_hev_lines: dict[int, set[str]] = {}
        # line_ref -> set of way_ids (for M1-M4 and H5-H9)
        self.highlight_way_ids: dict[str, set[int]] = {}
        self.all_highlight_ways: set[int] = set()

    def relation(self, r):
        if not r.tags or r.tags.get("type") != "route":
            return
        route_type = r.tags.get("route")
        if route_type not in TRANSIT_ROUTES:
            return
        ref = clean_field(r.tags.get("ref"))
        if not ref or len(ref) > 16:
            return

        ref_upper = ref.upper()
        is_metro = route_type == "subway" and ref_upper in METRO_LINE_COLORS
        is_hev = ref_upper in HEV_LINE_COLORS and route_type in ("light_rail", "train", "tram")

        dest = clean_field(r.tags.get("to"))
        if not dest:
            rel_name = clean_field(r.tags.get("name"))
            for sep in (" => ", " -> ", " → ", " - "):
                if sep in rel_name:
                    candidate = rel_name.rsplit(sep, 1)[-1].strip()
                    if 2 <= len(candidate) <= 48:
                        dest = candidate
                        break
        if len(dest) > 48:
            dest = dest[:45].rstrip() + "…"

        pair = (ref_upper if (is_metro or is_hev) else ref, dest)
        for m in r.members:
            if m.type == "n" and m.ref in self.known_node_ids and m.role in STOP_MEMBER_ROLES:
                self.node_routes.setdefault(m.ref, set()).add(pair)
                if is_metro:
                    self.node_metro_lines.setdefault(m.ref, set()).add(ref_upper)
                elif is_hev:
                    self.node_hev_lines.setdefault(m.ref, set()).add(ref_upper)
            elif m.type == "w" and (is_metro or is_hev) and m.role in ("", "forward", "backward"):
                self.highlight_way_ids.setdefault(ref_upper, set()).add(m.ref)
                self.all_highlight_ways.add(m.ref)


class HighlightWayCollector(osmium.SimpleHandler):
    def __init__(self, target_way_ids: set[int]):
        super().__init__()
        self.target_way_ids = target_way_ids
        self.way_coords: dict[int, list[list[float]]] = {}

    def way(self, w):
        if w.id not in self.target_way_ids:
            return
        coords = []
        for nd in w.nodes:
            if nd.location.valid():
                pt = [round(nd.location.lon, 5), round(nd.location.lat, 5)]
                if not coords or coords[-1] != pt:
                    coords.append(pt)
        if len(coords) >= 2:
            self.way_coords[w.id] = coords


def format_routes(route_set: set[tuple[str, str]]) -> str:
    if not route_set:
        return ""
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


def pick_highlight_color(stop_type: str, lines: set[str]) -> str:
    if stop_type == "M":
        for line in ("M1", "M2", "M3", "M4"):
            if line in lines:
                return METRO_LINE_COLORS[line]
        return "#005CA5"
    if stop_type == "H":
        for line in ("H5", "H6", "H7", "H8", "H9"):
            if line in lines:
                return HEV_LINE_COLORS[line]
        return "#821066"
    return ""


def cluster_by_distance(
    items: list[dict],
    radius_m: float,
    require_same_name: bool,
) -> list[dict]:
    # Sort primary stations first, then deterministically by name/coords
    items.sort(key=lambda x: (not x["is_primary"], x["name"].casefold(), x["lat"], x["lon"]))
    clusters: list[dict] = []
    for item in items:
        matched = None
        for c in clusters:
            if require_same_name and c["name"].casefold() != item["name"].casefold():
                continue
            if approx_dist_m(item["lat"], item["lon"], c["lat"], c["lon"]) <= radius_m:
                matched = c
                break
        if matched is not None:
            matched["routes"].update(item["routes"])
            matched["lines"].update(item["lines"])
            matched["sum_lat"] += item["lat"]
            matched["sum_lon"] += item["lon"]
            matched["count"] += 1
            if item["is_primary"] and not matched["is_primary"]:
                matched["lat"] = item["lat"]
                matched["lon"] = item["lon"]
                matched["name"] = item["name"]
                matched["is_primary"] = True
            elif not matched["is_primary"]:
                # Midpoint for non-primary opposite-side pairs
                matched["lat"] = round(matched["sum_lat"] / matched["count"], 5)
                matched["lon"] = round(matched["sum_lon"] / matched["count"], 5)
        else:
            clusters.append(
                {
                    "type": item["type"],
                    "lat": item["lat"],
                    "lon": item["lon"],
                    "sum_lat": item["lat"],
                    "sum_lon": item["lon"],
                    "count": 1,
                    "name": item["name"],
                    "is_primary": item["is_primary"],
                    "routes": set(item["routes"]),
                    "lines": set(item["lines"]),
                }
            )
    return clusters


def build_final_stops(
    nodes: dict[int, tuple[str, float, float, str, bool]],
    route_collector: RouteCollector,
) -> list[tuple[str, float, float, str, str, str]]:
    by_type: dict[str, list[dict]] = {"M": [], "H": [], "R": [], "T": [], "O": [], "B": []}

    for nid, (stop_type, lat, lon, name, is_primary) in nodes.items():
        routes = set(route_collector.node_routes.get(nid, set()))
        metro_lines = set(route_collector.node_metro_lines.get(nid, set()))
        hev_lines = set(route_collector.node_hev_lines.get(nid, set()))

        # Promote stop type if it belongs to Metro or HÉV route relations
        effective_type = stop_type
        lines: set[str] = set()
        if metro_lines:
            effective_type = "M"
            lines = metro_lines
        elif hev_lines:
            effective_type = "H"
            lines = hev_lines

        by_type[effective_type].append(
            {
                "type": effective_type,
                "lat": lat,
                "lon": lon,
                "name": name,
                "is_primary": is_primary,
                "routes": routes,
                "lines": lines,
            }
        )

    final_rows: list[tuple[str, float, float, str, str, str]] = []

    # Metro: merge all exits/platforms within 250m into 1 station dot
    for c in cluster_by_distance(by_type["M"], radius_m=250.0, require_same_name=False):
        final_rows.append(("M", c["lat"], c["lon"], c["name"], format_routes(c["routes"]), pick_highlight_color("M", c["lines"])))

    # HÉV: merge platforms within 200m into 1 station dot
    for c in cluster_by_distance(by_type["H"], radius_m=200.0, require_same_name=False):
        final_rows.append(("H", c["lat"], c["lon"], c["name"], format_routes(c["routes"]), pick_highlight_color("H", c["lines"])))

    # Train (MÁV / GYSEV): merge platforms within 280m into 1 station dot
    for c in cluster_by_distance(by_type["R"], radius_m=280.0, require_same_name=False):
        final_rows.append(("R", c["lat"], c["lon"], c["name"], format_routes(c["routes"]), ""))

    # Bus / Tram / Trolley: merge same-name opposite-side pairs within 120m into 1 midpoint pin
    for t in ("T", "O", "B"):
        grouped_by_name: dict[str, list[dict]] = {}
        for item in by_type[t]:
            grouped_by_name.setdefault(item["name"].casefold(), []).append(item)
        for group in grouped_by_name.values():
            for c in cluster_by_distance(group, radius_m=120.0, require_same_name=True):
                final_rows.append((t, c["lat"], c["lon"], c["name"], format_routes(c["routes"]), ""))

    final_rows.sort(key=lambda r: (r[0], r[1], r[2], r[3], r[4], r[5]))
    return final_rows


def build_lines_geojson(
    highlight_way_ids: dict[str, set[int]],
    way_coords: dict[int, list[list[float]]],
) -> dict:
    features = []
    for line_ref in sorted(highlight_way_ids.keys()):
        color = HIGHLIGHT_LINE_COLORS.get(line_ref)
        if not color:
            continue
        way_ids = sorted(highlight_way_ids[line_ref])
        segments = [way_coords[wid] for wid in way_ids if wid in way_coords]
        if not segments:
            continue
        features.append(
            {
                "type": "Feature",
                "properties": {"line": line_ref, "color": color},
                "geometry": {"type": "MultiLineString", "coordinates": segments},
            }
        )
    return {"type": "FeatureCollection", "features": features}


def download_pbf(dest: Path) -> None:
    print(f"Downloading {GEOFABRIK_HU_URL} -> {dest}")
    user_agent = "StopAlert-DatasetBuilder/1.0 (+https://github.com/kicsirigo/stop-alert)"
    curl_bin = shutil.which("curl")
    if curl_bin:
        cmd = [
            curl_bin,
            "-4",
            "-fSL",
            "--connect-timeout",
            "30",
            "--retry",
            "4",
            "--retry-delay",
            "5",
            "--retry-all-errors",
            "-A",
            user_agent,
            "-o",
            str(dest),
            GEOFABRIK_HU_URL,
        ]
        subprocess.run(cmd, check=True)
        return

    req = urllib.request.Request(
        GEOFABRIK_HU_URL,
        headers={"User-Agent": user_agent},
    )
    for attempt in range(1, 5):
        try:
            with urllib.request.urlopen(req, timeout=180) as resp, open(dest, "wb") as out:
                while True:
                    chunk = resp.read(1024 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
            return
        except Exception as exc:
            if attempt == 4:
                raise
            wait_sec = attempt * 10
            print(f"Download attempt {attempt} failed ({exc}); retrying in {wait_sec}s...")
            time.sleep(wait_sec)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--pbf", type=Path, default=None, help="Path to existing hungary-latest.osm.pbf")
    parser.add_argument(
        "--out",
        type=Path,
        default=Path("app/src/main/assets/hu_transit_stops.bin"),
        help="Output gzipped TSV path",
    )
    parser.add_argument(
        "--lines-out",
        type=Path,
        default=Path("app/src/main/assets/hu_transit_lines.bin"),
        help="Output gzipped GeoJSON path for Metro/HÉV lines",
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
        print(
            f"  Attached routes to {len(route_collector.node_routes)} stops; "
            f"collected {len(route_collector.all_highlight_ways)} Metro/HÉV ways"
        )

        print(f"Pass 3 (Metro/HÉV way geometries): {pbf_path}")
        way_collector = HighlightWayCollector(route_collector.all_highlight_ways)
        way_collector.apply_file(str(pbf_path), locations=True)
        print(f"  Resolved {len(way_collector.way_coords)} Metro/HÉV way geometries")

        final_rows = build_final_stops(node_collector.nodes, route_collector)

        args.out.parent.mkdir(parents=True, exist_ok=True)
        with open(args.out, "wb") as raw_f:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw_f, mtime=0) as gz:
                for stop_type, lat, lon, name, routes, color in final_rows:
                    line = f"{lat:.5f}\t{lon:.5f}\t{stop_type}\t{name}\t{routes}\t{color}\n"
                    gz.write(line.encode("utf-8"))

        geojson = build_lines_geojson(route_collector.highlight_way_ids, way_collector.way_coords)
        args.lines_out.parent.mkdir(parents=True, exist_ok=True)
        with open(args.lines_out, "wb") as raw_f:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw_f, mtime=0) as gz:
                gz.write(json.dumps(geojson, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))

        counts = {}
        with_routes = 0
        for stop_type, _, _, _, routes, _ in final_rows:
            counts[stop_type] = counts.get(stop_type, 0) + 1
            if routes:
                with_routes += 1
        stops_kb = os.path.getsize(args.out) / 1024.0
        lines_kb = os.path.getsize(args.lines_out) / 1024.0
        print(
            f"Wrote {len(final_rows)} stops ({counts}, {with_routes} with routes) -> {args.out} ({stops_kb:.1f} KB)"
        )
        print(
            f"Wrote {len(geojson['features'])} Metro/HÉV line features -> {args.lines_out} ({lines_kb:.1f} KB)"
        )
    finally:
        if tmp_dir is not None:
            tmp_dir.cleanup()


if __name__ == "__main__":
    main()
