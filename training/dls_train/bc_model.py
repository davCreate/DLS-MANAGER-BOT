"""Behaviour cloning models (PyTorch, optional import) and training loop.
Heads: move (2, tanh regression) + button (3-class logits)."""
from __future__ import annotations
import json
from dataclasses import dataclass, asdict
from pathlib import Path

import numpy as np

try:
    import torch
    import torch.nn as nn
    import torch.nn.functional as F
    HAS_TORCH = True
except ImportError:  # data tools work without torch
    torch = nn = F = None
    HAS_TORCH = False

from .features import VECTOR_DIM


def require_torch():
    if not HAS_TORCH:
        raise RuntimeError("PyTorch not installed: pip install torch --index-url https://download.pytorch.org/whl/cpu")


if HAS_TORCH:
    class BCMLP(nn.Module):
        def __init__(self, in_dim=VECTOR_DIM, hidden=64, layers=2):
            super().__init__()
            mods, d = [], in_dim
            for _ in range(layers):
                mods += [nn.Linear(d, hidden), nn.ReLU()]
                d = hidden
            self.body = nn.Sequential(*mods)
            self.move = nn.Linear(d, 2)
            self.button = nn.Linear(d, 3)

        def forward(self, x):
            h = self.body(x)
            return torch.tanh(self.move(h)), self.button(h)

    class BCCNN(nn.Module):
        """Small CNN for atlas_minimap input (N,3,H,W)."""
        def __init__(self, ch=(16, 32, 64)):
            super().__init__()
            c, mods = 3, []
            for o in ch:
                mods += [nn.Conv2d(c, o, 3, padding=1), nn.ReLU(), nn.MaxPool2d(2)]
                c = o
            self.conv = nn.Sequential(*mods, nn.AdaptiveAvgPool2d(1), nn.Flatten())
            self.move = nn.Linear(c, 2)
            self.button = nn.Linear(c, 3)

        def forward(self, x):
            h = self.conv(x)
            return torch.tanh(self.move(h)), self.button(h)


@dataclass
class TrainConfig:
    mode: str = "vector"       # vector | atlas
    hidden: int = 64
    layers: int = 2
    epochs: int = 10
    batch_size: int = 256
    lr: float = 1e-3
    button_weight: float = 1.0
    seed: int = 0
    val_frac: float = 0.2


def make_model(cfg: TrainConfig):
    require_torch()
    return BCMLP(VECTOR_DIM, cfg.hidden, cfg.layers) if cfg.mode == "vector" else BCCNN()


def set_seed(seed: int):
    require_torch()
    np.random.seed(seed)
    torch.manual_seed(seed)


def bc_loss(model, x, move, button, button_weight=1.0):
    pm, pb = model(x)
    return F.mse_loss(pm, move) + button_weight * F.cross_entropy(pb, button)


def predict(model, X: np.ndarray, batch=2048):
    """Return (move (N,2), button logits (N,3)) as numpy."""
    model.eval()
    ms, bs = [], []
    with torch.no_grad():
        for i in range(0, len(X), batch):
            m, b = model(torch.as_tensor(X[i:i + batch]))
            ms.append(m.numpy()); bs.append(b.numpy())
    return np.concatenate(ms), np.concatenate(bs)


def save_checkpoint(model, cfg: TrainConfig, path, extra: dict | None = None):
    """Writes <path> (state_dict) and <path>.config.json next to it."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    torch.save(model.state_dict(), path)
    Path(str(path) + ".config.json").write_text(json.dumps({**asdict(cfg), **(extra or {})}, indent=2))


def load_checkpoint(path):
    require_torch()
    cfg = json.loads(Path(str(path) + ".config.json").read_text())
    tc = TrainConfig(**{k: v for k, v in cfg.items() if k in TrainConfig.__dataclass_fields__})
    model = make_model(tc)
    model.load_state_dict(torch.load(path, weights_only=True))
    model.eval()
    return model, tc, cfg


def train_bc(Xtr, mtr, btr, Xva, mva, bva, cfg: TrainConfig, out_dir, extra: dict | None = None) -> dict:
    """Train; saves last.pt and best.pt (by val loss) + config JSON. Returns history dict."""
    require_torch()
    set_seed(cfg.seed)
    model = make_model(cfg)
    opt = torch.optim.Adam(model.parameters(), lr=cfg.lr)
    Xtr_t, mtr_t, btr_t = (torch.as_tensor(a) for a in (Xtr, mtr, btr.astype(np.int64)))
    Xva_t, mva_t, bva_t = (torch.as_tensor(a) for a in (Xva, mva, bva.astype(np.int64)))
    gen = torch.Generator().manual_seed(cfg.seed)
    out = Path(out_dir)
    hist, best = {"train_loss": [], "val_loss": []}, float("inf")
    for ep in range(cfg.epochs):
        model.train()
        perm = torch.randperm(len(Xtr_t), generator=gen)
        tot = 0.0
        for i in range(0, len(perm), cfg.batch_size):
            idx = perm[i:i + cfg.batch_size]
            loss = bc_loss(model, Xtr_t[idx], mtr_t[idx], btr_t[idx], cfg.button_weight)
            opt.zero_grad(); loss.backward(); opt.step()
            tot += loss.item() * len(idx)
        model.eval()
        with torch.no_grad():
            vl = bc_loss(model, Xva_t, mva_t, bva_t, cfg.button_weight).item() if len(Xva_t) else float("nan")
        hist["train_loss"].append(tot / len(perm)); hist["val_loss"].append(vl)
        print(f"epoch {ep + 1}/{cfg.epochs} train {hist['train_loss'][-1]:.4f} val {vl:.4f}")
        save_checkpoint(model, cfg, out / "last.pt", extra)
        if vl < best or len(Xva_t) == 0:
            best = vl
            save_checkpoint(model, cfg, out / "best.pt", extra)
    return hist
