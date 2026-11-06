#!/usr/bin/env python3
"""Fake HLS viewers for load testing. Python 3 standard library only.

Usage:
  python3 -I hls_viewers.py --master URL[,URL...] --viewers 100 --seconds 300
  python3 -I hls_viewers.py --self-test

Each viewer is a thread. It polls the best-quality variant playlist every 2 s
and downloads new segments. Viewers are split evenly across the master URLs.
A viewer joins at the newest segment; segments from before it joined are never
counted. A miss is counted only when the playlist has moved past a segment the
viewer never downloaded.

Prints a JSON summary. avg_mbps is the mean download rate per viewer. pass is
true when missed_segments == 0 and p99_segment_seconds < 2. This only reads
from the server. Exit code: 0 pass, 1 fail, 2 master playlist unreachable.
"""
import argparse
import json
import sys
import threading
import time
import unittest
import urllib.request
from urllib.parse import urljoin

POLL_SECONDS = 2.0
HTTP_TIMEOUT = 10.0


def parse_variant(master_text, base_url):
    """URL of the highest-BANDWIDTH variant. A media playlist is returned as is."""
    best, best_bw, pending = None, -1, None
    for line in master_text.splitlines():
        line = line.strip()
        if line.startswith("#EXT-X-STREAM-INF:"):
            pending = 0
            for part in line.split(":", 1)[1].split(","):
                if part.startswith("BANDWIDTH="):
                    pending = int(part.split("=", 1)[1])
        elif line and not line.startswith("#") and pending is not None:
            if pending > best_bw:
                best, best_bw = line, pending
            pending = None
    return urljoin(base_url, best) if best else base_url


def parse_media(text):
    """(media sequence, [segment uris]) of a media playlist."""
    seq, segs = 0, []
    for line in text.splitlines():
        line = line.strip()
        if line.startswith("#EXT-X-MEDIA-SEQUENCE:"):
            seq = int(line.split(":", 1)[1])
        elif line and not line.startswith("#"):
            segs.append(line)
    return seq, segs


def plan_segments(next_seq, media_seq, segs):
    """Returns (to download as [(seq, uri)], missed count, new next_seq).

    next_seq None means the viewer is joining: start at the newest segment.
    """
    if not segs:
        return [], 0, next_seq
    end = media_seq + len(segs)
    if next_seq is None:
        next_seq = end - 1
    missed = max(0, media_seq - next_seq)
    start = max(next_seq, media_seq)
    return [(s, segs[s - media_seq]) for s in range(start, end)], missed, max(next_seq, end)


def percentile(values, pct):
    if not values:
        return 0.0
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * pct / 100))]


def summarize(viewers, total_bytes, seconds, segments, missed, durations):
    p99 = percentile(durations, 99)
    return {
        "viewers": viewers,
        "total_bytes": total_bytes,
        "avg_mbps": round(total_bytes * 8 / 1e6 / seconds / max(viewers, 1), 3),
        "segments_downloaded": segments,
        "missed_segments": missed,
        "p99_segment_seconds": round(p99, 3),
        "pass": segments > 0 and missed == 0 and p99 < 2,
    }


def fetch(url):
    with urllib.request.urlopen(url, timeout=HTTP_TIMEOUT) as r:
        return r.read()


class Stats:
    def __init__(self):
        self.lock = threading.Lock()
        self.bytes = self.segments = self.missed = 0
        self.durations = []

    def add_segment(self, size, took):
        with self.lock:
            self.bytes += size
            self.segments += 1
            self.durations.append(took)

    def add_missed(self, n):
        with self.lock:
            self.missed += n


def viewer(variant_url, stats, deadline):
    next_seq = None
    while time.monotonic() < deadline:
        started = time.monotonic()
        try:
            media_seq, segs = parse_media(fetch(variant_url).decode("utf-8", "replace"))
        except Exception:
            media_seq, segs = 0, []
        todo, missed, next_seq = plan_segments(next_seq, media_seq, segs)
        stats.add_missed(missed)
        for seq, uri in todo:
            if time.monotonic() >= deadline:
                break
            t0 = time.monotonic()
            try:
                size = len(fetch(urljoin(variant_url, uri)))
            except Exception:
                # Retry on the next poll; if the playlist moves on it counts as missed.
                next_seq = seq
                break
            stats.add_segment(size, time.monotonic() - t0)
        time.sleep(max(0.0, POLL_SECONDS - (time.monotonic() - started)))


def run(masters, viewers, seconds):
    variants = [parse_variant(fetch(m).decode("utf-8", "replace"), m) for m in masters]
    stats = Stats()
    start = time.monotonic()
    deadline = start + seconds
    threads = [
        threading.Thread(target=viewer, args=(variants[i % len(variants)], stats, deadline), daemon=True)
        for i in range(viewers)
    ]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    return summarize(viewers, stats.bytes, time.monotonic() - start,
                     stats.segments, stats.missed, stats.durations)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--master", help="master playlist URL, or several separated by commas")
    p.add_argument("--viewers", type=int, default=100)
    p.add_argument("--seconds", type=int, default=300)
    p.add_argument("--self-test", action="store_true")
    a = p.parse_args()
    if a.self_test:
        unittest.main(argv=[sys.argv[0]], module=__name__)
    if not a.master or a.viewers < 1 or a.seconds < 1:
        p.error("--master is required; --viewers and --seconds must be at least 1")
    masters = [u.strip() for u in a.master.split(",") if u.strip()]
    try:
        summary = run(masters, a.viewers, a.seconds)
    except Exception as e:
        print("could not fetch the master playlist: %s" % e, file=sys.stderr)
        return 2
    print(json.dumps(summary, indent=2))
    return 0 if summary["pass"] else 1


MASTER = """#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=700000,RESOLUTION=640x360
360p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=2628000,RESOLUTION=1280x720
720p/index.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480
480p/index.m3u8
"""


class Tests(unittest.TestCase):
    def test_parse_variant_picks_highest_bandwidth(self):
        url = parse_variant(MASTER, "http://h/hls/abc/master.m3u8")
        self.assertEqual(url, "http://h/hls/abc/720p/index.m3u8")

    def test_detects_missed_segment_from_sequence_gap(self):
        # Viewer saw sequence 10 and 11, wants 12. Playlist now starts at 13, 2 listed.
        todo, missed, nxt = plan_segments(12, 13, ["s13.ts", "s14.ts"])
        self.assertEqual(missed, 1)
        self.assertEqual(todo, [(13, "s13.ts"), (14, "s14.ts")])
        self.assertEqual(nxt, 15)

    def test_no_miss_when_playlist_overlaps(self):
        todo, missed, nxt = plan_segments(12, 10, ["a", "b", "c", "d"])
        self.assertEqual((missed, nxt), (0, 14))
        self.assertEqual(todo, [(12, "c"), (13, "d")])

    def test_joining_viewer_starts_at_newest_and_counts_no_miss(self):
        todo, missed, nxt = plan_segments(None, 500, ["a", "b", "c"])
        self.assertEqual(todo, [(502, "c")])
        self.assertEqual((missed, nxt), (0, 503))

    def test_summary_pass_rules(self):
        base = dict(viewers=1, total_bytes=1000, seconds=10, segments=5, missed=0,
                    durations=[0.1, 0.2])
        self.assertTrue(summarize(**base)["pass"])
        self.assertFalse(summarize(**{**base, "missed": 1})["pass"])
        self.assertFalse(summarize(**{**base, "durations": [0.1, 2.5]})["pass"])
        self.assertFalse(summarize(**{**base, "segments": 0, "durations": []})["pass"])


if __name__ == "__main__":
    sys.exit(main())
