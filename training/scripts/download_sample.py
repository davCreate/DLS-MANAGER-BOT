"""Download ONE episode from the AutoDLS dataset. Explicit opt-in (--yes). Never downloads the full set.
usage: python scripts/download_sample.py --include ep_<id> --yes [--out data]"""
import argparse
import re
import urllib.request
from pathlib import Path

BASE = "https://huggingface.co/datasets/tqk2811/AutoDLS-facts-fact1-raw/resolve/main/video"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--include", required=True, help="single episode, e.g. ep_0123 (no wildcards)")
    ap.add_argument("--out", default="data")
    ap.add_argument("--yes", action="store_true", help="confirm download")
    a = ap.parse_args()
    if not re.fullmatch(r"ep_[A-Za-z0-9]+", a.include):
        raise SystemExit("--include must be exactly one episode id like ep_0123")
    eid, num = a.include, a.include.split("_", 1)[1]
    print("WARNING: the full dataset is ~47 GB. This fetches ONE episode (frames.mkv is typically ~10-30 MB).")
    if not a.yes:
        raise SystemExit("not downloading: re-run with --yes to confirm")
    d = Path(a.out) / eid
    d.mkdir(parents=True, exist_ok=True)
    for name in (f"!{eid}.jsonl", f"!meta_{num}.json", "frames.mkv"):
        url = f"{BASE}/{eid}/{urllib.request.quote(name)}"
        print("GET", url)
        try:
            urllib.request.urlretrieve(url, d / name)
        except Exception as e:  # meta may be missing for early episodes
            print("  failed:", e)
    print("done ->", d)


if __name__ == "__main__":
    main()
