"""Exploration strategies: callables (move, button) -> (move, button)."""
from __future__ import annotations
import numpy as np


class EpsilonRandom:
    """With prob eps replace the action by a random unit-circle move + random button."""
    def __init__(self, eps=0.1, seed=0):
        self.eps, self.rng = eps, np.random.RandomState(seed)

    def __call__(self, move, button):
        if self.rng.rand() < self.eps:
            ang, rad = self.rng.uniform(0, 2 * np.pi), np.sqrt(self.rng.rand())
            return np.array([rad * np.cos(ang), rad * np.sin(ang)], np.float32), int(self.rng.randint(3))
        return move, button


class GaussianNoise:
    """Additive move noise, re-clamped to the unit circle."""
    def __init__(self, sigma=0.1, seed=0):
        self.sigma, self.rng = sigma, np.random.RandomState(seed)

    def __call__(self, move, button):
        m = np.asarray(move, np.float32) + self.rng.normal(0, self.sigma, 2).astype(np.float32)
        n = np.linalg.norm(m)
        return (m / n if n > 1 else m), button


def make_exploration(kind: str, seed=0, **kw):
    return {"epsilon": EpsilonRandom, "gaussian": GaussianNoise}[kind](seed=seed, **kw)
