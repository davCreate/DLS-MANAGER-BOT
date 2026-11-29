"""Policy interface + MLP policy (deterministic mean move, argmax button)."""
from __future__ import annotations
from typing import Protocol

import numpy as np

from ..bc_model import BCMLP, torch
from ..features import VECTOR_DIM


class Policy(Protocol):
    def act(self, obs: np.ndarray) -> tuple[np.ndarray, int]:
        """obs (VECTOR_DIM,) -> (move (2,), button index)."""


class MLPPolicy:
    def __init__(self, hidden=64, layers=2, in_dim=VECTOR_DIM):
        self.net = BCMLP(in_dim, hidden, layers)

    def act(self, obs):
        self.net.eval()
        with torch.no_grad():
            m, b = self.net(torch.as_tensor(np.asarray(obs, np.float32))[None])
        return m[0].numpy(), int(b[0].argmax())


class ExplorationPolicy:
    """Wraps a policy with an exploration strategy: strategy(move, button) -> (move, button)."""
    def __init__(self, base: Policy, strategy):
        self.base, self.strategy = base, strategy

    def act(self, obs):
        return self.strategy(*self.base.act(obs))
