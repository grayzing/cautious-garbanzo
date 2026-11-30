#!/usr/bin/env python3
"""Cross-check the app's departure queries against the raw GTFS feeds.

Reads the "CHECK" lines printed by ImportTest and recomputes each answer directly from the
GTFS zips with an independent, straightforward implementation of the GTFS rules.

Usage: python3 tools/verify_departures.py GTFS_DIR test_output.txt
"""
import csv
import io
import sys
import zipfile
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

LA = ZoneInfo("America/Los_Angeles")
FEEDS = {
    "rta": ["rta.zip"],
    "omni": ["omni.zip"],
    "foothill": ["foothill.zip"],
    "metro": ["metrobus.zip", "metrorail.zip"],
}
N = 6


def rows(z, name):
    with z.open(name) as f:
        yield from csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig"))


def secs(t):
    h, m, s = (int(x) for x in t.strip().split(":"))
    return h * 3600 + m * 60 + s


class Feed:
    def __init__(self, gtfs_dir, agency):
        self.trips = {}       # gid -> (route gid, service gid)
        self.calendar = []    # (service gid, weekday flags, start, end)
        self.exceptions = {}  # (service gid, yyyymmdd) -> type
        self.by_stop = {}     # stop gid -> [(dep secs, trip gid, seq)]
        self.last_seq = {}
        days = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
        for i, name in enumerate(FEEDS[agency]):
            px = f"{i}:"
            z = zipfile.ZipFile(f"{gtfs_dir}/{name}")
            for r in rows(z, "trips.txt"):
                self.trips[px + r["trip_id"]] = (px + r["route_id"], px + r["service_id"])
            if "calendar.txt" in z.namelist():
                for r in rows(z, "calendar.txt"):
                    self.calendar.append((px + r["service_id"], [r[d] == "1" for d in days],
                                          int(r["start_date"]), int(r["end_date"])))
            if "calendar_dates.txt" in z.namelist():
                for r in rows(z, "calendar_dates.txt"):
                    self.exceptions[(px + r["service_id"], int(r["date"]))] = int(r["exception_type"])
            for r in rows(z, "stop_times.txt"):
                trip, seq = px + r["trip_id"], int(r["stop_sequence"])
                self.by_stop.setdefault(px + r["stop_id"], []).append((secs(r["departure_time"]), trip, seq))
                self.last_seq[trip] = max(self.last_seq.get(trip, -1), seq)

    def active(self, service, d):
        key = d.year * 10000 + d.month * 100 + d.day
        exc = self.exceptions.get((service, key))
        if exc == 1:
            return True
        if exc == 2:
            return False
        return any(s == service and flags[d.weekday()] and start <= key <= end
                   for s, flags, start, end in self.calendar)

    def departures(self, stop, now):
        today = datetime.fromtimestamp(now, LA).date()
        out = []
        for k in (-1, 0, 1):
            d = today + timedelta(days=k)
            base = int((datetime.combine(d, time(12), LA) - timedelta(hours=12)).timestamp())
            for dep, trip, seq in self.by_stop.get(stop, []):
                t = base + dep
                if not (now - 30 <= t < now + 24 * 3600):
                    continue
                if trip not in self.trips or seq == self.last_seq[trip]:
                    continue
                route, service = self.trips[trip]
                if self.active(service, d):
                    out.append((t, route))
        out.sort()
        return [f"{datetime.fromtimestamp(t, LA).replace(tzinfo=None).isoformat(timespec='minutes')}/{r}"
                for t, r in out[:N]]


def main():
    gtfs_dir, log = sys.argv[1], sys.argv[2]
    feeds, ok, bad = {}, 0, 0
    for line in open(log):
        line = line.strip()
        if not line.startswith("CHECK "):
            continue
        head, _, got = line.rstrip("\n").partition(" |")
        _, agency, stop, now = head.split(" ")
        if agency not in feeds:
            feeds[agency] = Feed(gtfs_dir, agency)
        want = feeds[agency].departures(stop, int(now))
        # Compare at minute precision: "2026-11-30T08:10:16/0:4" -> "2026-11-30T08:10/0:4"
        got_list = [g.split("/", 1)[0][:16] + "/" + g.split("/", 1)[1] for g in got.split()]
        if got_list == want:
            ok += 1
        else:
            bad += 1
            print(f"MISMATCH {agency} stop={stop} now={now}\n  app:    {got_list}\n  python: {want}")
    print(f"{ok} matched, {bad} mismatched")
    sys.exit(1 if bad or not ok else 0)


if __name__ == "__main__":
    main()
