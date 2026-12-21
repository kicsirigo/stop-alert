#!/usr/bin/env python3
"""
Extracts all Hungarian public transit stops (local & intercity bus, rail/HÉV,
tram, metro, trolley) from a Geofabrik hungary-latest.osm.pbf extract into a
deterministic, compact gzipped TSV asset for Stop Alert.

Usage:
    python3 scripts/build-hu-stops.py [--pbf /path/to/hungary-latest.osm.pbf] [--out app/src/main/assets/hu_transit_stops.tsv.gz]
"""

import argparse
import gzip
import os
import tempfile
import urllib.request
from pathlib import Path

import osmium

GEOFABRIK_HU_URL = "https://download.geofabrik.de/europe/hungary-latest.osm.pbf"
HU_MIN_LAT, HU_MAX_LAT = 45.737, 48.585
HU_MIN_LON, HU_MAX_LON = 16.113, 22.897


def classify_stop(tags) -> str | None:
    railway = tags.get("railway")
    highway = tags.get("highway")
    amenity = tags.get("amenity")
    pt = tags.get("public_transport")

    if railway == "subway_entrance" or tags.get("subway") == "yes":
        return "M"
    if railway == "tram_stop" or tags.get("tram") == "yes":
        return "T"
    if railway in ("station", "halt", "stop") or tags.get("train") == "yes" or tags.get("light_rail") == "yes":
        return "R"
    if tags.get("trolleybus") == "yes":
        return "O"
    if highway == "bus_stop" or amenity == "bus_station" or tags.get("bus") == "yes":
        return "B"
    if pt in ("stop_position", "platform"):
        return "B"
    return None


class StopCollector(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.seen: set[tuple[str, str, int, int]] = set()
        self.stops: list[tuple[str, float, float, str]] = []

    def node(self, n):
        if not n.location.valid() or not n.tags:
            return
        name = n.tags.get("name")
        if not name:
            return
        clean_name = " ".join(name.replace("\t", " ").replace("\r", " ").replace("\n", " ").split())
        if not clean_name:
            return

        stop_type = classify_stop(n.tags)
        if stop_type is None:
            return

        lat = n.location.lat
        lon = n.location.lon
        if not (HU_MIN_LAT <= lat <= HU_MAX_LAT and HU_MIN_LON <= lon <= HU_MAX_LON):
            return

        dedup_key = (clean_name.casefold(), stop_type, int(lat * 2200), int(lon * 2200))
        if dedup_key in self.seen:
            return
        self.seen.add(dedup_key)
        self.stops.append((stop_type, round(lat, 5), round(lon, 5), clean_name))


def download_pbf(dest: Path) -> None:
    print(f"Downloading {GEOFABRIK_HU_URL} -> {dest}")
    req = urllib.request.Request(
        GEOFABRIK_HU_URL,
        headers={"User-Agent": "StopAlert-DatasetBuilder/1.0 (+https://github.com/kicsirigo/stop-alert)"},
    )
    with urllib.request.urlopen(req, timeout=120) as resp, open(dest, "wb") as out:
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
        default=Path("app/src/main/assets/hu_transit_stops.tsv.gz"),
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
        print(f"Parsing {pbf_path} ...")
        collector = StopCollector()
        collector.apply_file(str(pbf_path), locations=False)

        # Sort deterministically so unchanged data produces identical gzip bytes
        collector.stops.sort(key=lambda r: (r[0], r[1], r[2], r[3]))

        args.out.parent.mkdir(parents=True, exist_ok=True)
        with open(args.out, "wb") as raw_f:
            with gzip.GzipFile(filename="", mode="wb", fileobj=raw_f, mtime=0) as gz:
                for stop_type, lat, lon, name in collector.stops:
                    line = f"{lat:.5f}\t{lon:.5f}\t{stop_type}\t{name}\n"
                    gz.write(line.encode("utf-8"))

        counts = {}
        for stop_type, _, _, _ in collector.stops:
            counts[stop_type] = counts.get(stop_type, 0) + 1
        size_kb = os.path.getsize(args.out) / 1024.0
        print(f"Wrote {len(collector.stops)} stops ({counts}) -> {args.out} ({size_kb:.1f} KB)")
    finally:
        if tmp_dir is not None:
            tmp_dir.cleanup()


if __name__ == "__main__":
    main()
