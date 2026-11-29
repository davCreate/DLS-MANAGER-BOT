"""Inspect an episode dir: filtering stats, frame/step alignment, action/vector stats.
usage: python scripts/inspect_episode.py <episode_dir> [--no-frames]"""
import argparse
import json

import _common  # noqa: F401
import numpy as np
from dls_train.dataset import alignment_report, atlas_regions, find_episodes, read_frames, read_jsonl, build_episode
from dls_train.features import VECTOR_FIELDS, atlas_vector_features


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("path")
    ap.add_argument("--no-frames", action="store_true")
    ap.add_argument("--min-steps", type=int, default=300)
    a = ap.parse_args()
    for eid, j, m, v in find_episodes(a.path):
        recs = read_jsonl(j)
        meta = json.loads(m.read_text(encoding="utf-8")) if m else {}
        print(f"== {eid}: {len(recs)} records, meta={'yes' if m else 'missing'}, eval={meta.get('eval')}")
        ep = build_episode(recs, eid, meta, v, a.min_steps)
        if ep is None:
            print("  dropped (empty/too short)")
            continue
        print("  filter stats:", ep.stats)
        print("  buttons (none,A,B):", np.bincount(ep.button, minlength=3).tolist(),
              "mean|move|: %.3f" % np.hypot(*ep.move.T).mean())
        if v and not a.no_frames:
            frames = read_frames(v)
            print("  alignment:", alignment_report(len(frames), ep.step.tolist(), meta))
            if frames:
                h, w = frames[0].shape[:2]
                print(f"  frame {w}x{h}, regions:", atlas_regions(w, h))
                n = min(len(frames), 600)
                X = atlas_vector_features(frames[:n], ep.hud[:n] if len(ep.hud) >= n else np.zeros((n, 5)))
                for k, name in enumerate(VECTOR_FIELDS):
                    print(f"    {name:18s} mean {X[:, k].mean():+.3f} std {X[:, k].std():.3f}")
                print(f"  ball detected in {(X[:, 2] > 0).mean():.1%} of first {n} frames")


if __name__ == "__main__":
    main()
