"""Offline reward-/advantage-weighted regression over recorded episodes.
Advantage = discounted return-to-go minus dataset mean (no learned value net: simple baseline).
awr: w = exp(adv / (std * beta)); rwr: w = exp(normalized return / beta). Weights clipped, mean-normalized."""
from __future__ import annotations
from pathlib import Path

import numpy as np

from ..bc_model import F, TrainConfig, require_torch, save_checkpoint, set_seed, torch
from .policies import MLPPolicy


def returns_to_go(rewards: np.ndarray, gamma: float) -> np.ndarray:
    out = np.zeros_like(rewards)
    acc = 0.0
    for i in range(len(rewards) - 1, -1, -1):
        acc = rewards[i] + gamma * acc
        out[i] = acc
    return out


def compute_weights(ret: np.ndarray, mode="awr", beta=1.0, clip=20.0) -> np.ndarray:
    if mode == "awr":
        w = np.exp(np.clip((ret - ret.mean()) / ((ret.std() + 1e-8) * beta), -10, 10))
    elif mode == "rwr":
        w = np.exp(np.clip((ret - ret.min()) / (ret.max() - ret.min() + 1e-8) / beta, -10, 10))
    else:
        raise ValueError(mode)
    w = np.minimum(w, clip)
    return (w / w.mean()).astype(np.float32)


def train_awr(X, move, button, weights, cfg: TrainConfig, out_dir, extra=None) -> dict:
    """Weighted BC; writes awr.pt + awr.pt.config.json. Returns loss history."""
    require_torch()
    set_seed(cfg.seed)
    pol = MLPPolicy(cfg.hidden, cfg.layers)
    opt = torch.optim.Adam(pol.net.parameters(), lr=cfg.lr)
    Xt, mt, bt, wt = (torch.as_tensor(a) for a in (X, move, button.astype(np.int64), weights))
    gen = torch.Generator().manual_seed(cfg.seed)
    hist = {"loss": []}
    for _ in range(cfg.epochs):
        pol.net.train()
        perm = torch.randperm(len(Xt), generator=gen)
        tot = 0.0
        for i in range(0, len(perm), cfg.batch_size):
            idx = perm[i:i + cfg.batch_size]
            pm, pb = pol.net(Xt[idx])
            per = ((pm - mt[idx]) ** 2).sum(1) + cfg.button_weight * F.cross_entropy(pb, bt[idx], reduction="none")
            loss = (wt[idx] * per).mean()
            opt.zero_grad()
            loss.backward()
            opt.step()
            tot += loss.item() * len(idx)
        hist["loss"].append(tot / len(perm))
    save_checkpoint(pol.net, cfg, Path(out_dir) / "awr.pt", extra)
    return hist
