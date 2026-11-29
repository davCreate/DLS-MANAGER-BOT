"""Shared helpers for CLI scripts (also puts training/ on sys.path)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from dls_train.dataset import VectorData, episode_to_vector, load_episodes  # noqa: E402


def load_vector_data(data=None, app_export=None, min_steps=300, verbose=True) -> VectorData:
    parts = []
    if data:
        eps, rep = load_episodes(data, min_steps=min_steps)
        if verbose:
            print("episode load report:", rep)
        for ep in eps:
            if ep.mkv is None:
                print(f"skip {ep.ep_id}: no frames.mkv")
                continue
            parts.append(episode_to_vector(ep))
    if app_export:
        from dls_train.app_export import read_app_export
        parts.append(read_app_export(app_export))
    if not parts:
        raise SystemExit("no data loaded")
    return VectorData.concat(parts)
