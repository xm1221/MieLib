"""Hex Casting pattern geometry, signature math, and canonical shape keys."""

from __future__ import annotations

import random
from typing import Iterable

DIRS: tuple[str, ...] = (
    "NORTH_EAST",
    "EAST",
    "SOUTH_EAST",
    "SOUTH_WEST",
    "WEST",
    "NORTH_WEST",
)

# Axial (q, r) step for each HexDir (matches HexDir.asDelta() in Hex Casting 0.11.4).
DELTAS: tuple[tuple[int, int], ...] = (
    (1, -1),   # NORTH_EAST
    (1, 0),    # EAST
    (0, 1),    # SOUTH_EAST
    (-1, 1),   # SOUTH_WEST
    (-1, 0),   # WEST
    (0, -1),   # NORTH_WEST
)

# Relative turn letters matching HexAngle enum ordinal order.
ANGLES = "wedsaq"
ANGLE_INDEX = {ch: i for i, ch in enumerate(ANGLES)}
DIR_INDEX = {name: i for i, name in enumerate(DIRS)}


def validate_dir(start_dir: str) -> str:
    d = start_dir.strip().upper()
    if d not in DIR_INDEX:
        raise ValueError(f"未知的 HexDir: {start_dir}")
    return d


def validate_signature(sig: str) -> str:
    s = sig.strip().lower()
    for ch in s:
        if ch not in ANGLE_INDEX:
            raise ValueError(f"签名包含非法字符 '{ch}'（仅允许 q w e a s d）")
    return s


def dirs_from(start_dir: str, sig: str) -> list[int]:
    """Return direction indices for every stroke segment (length = len(sig) + 1)."""
    d = DIR_INDEX[validate_dir(start_dir)]
    s = validate_signature(sig)
    out = [d]
    for ch in s:
        d = (d + ANGLE_INDEX[ch]) % 6
        out.append(d)
    return out


def points_from(start_dir: str, sig: str) -> list[tuple[int, int]]:
    """Return axial lattice points (q, r) visited by the pattern, starting at (0, 0)."""
    q, r = 0, 0
    pts = [(q, r)]
    for d in dirs_from(start_dir, sig):
        dq, dr = DELTAS[d]
        q += dq
        r += dr
        pts.append((q, r))
    return pts


def undirected_edges(points: list[tuple[int, int]]) -> tuple[list[tuple[tuple[int, int], tuple[int, int]]], bool]:
    """Return canonicalized undirected edges and whether any edge is traversed more than once."""
    seen: set[tuple[tuple[int, int], tuple[int, int]]] = set()
    edges: list[tuple[tuple[int, int], tuple[int, int]]] = []
    duplicate = False
    for a, b in zip(points, points[1:]):
        edge = (a, b) if a <= b else (b, a)
        if edge in seen:
            duplicate = True
        seen.add(edge)
        edges.append(edge)
    return edges, duplicate


def rotate_cw(q: int, r: int, steps: int) -> tuple[int, int]:
    """Rotate axial coordinate (q, r) clockwise by steps * 60 degrees."""
    steps %= 6
    for _ in range(steps):
        q, r = -r, q + r
    return q, r


def shape_key(start_dir: str, sig: str) -> tuple[tuple[tuple[int, int], tuple[int, int]], ...]:
    """Return translation- and rotation-invariant canonical undirected edge tuple."""
    pts = points_from(start_dir, sig)
    raw_edges, _ = undirected_edges(pts)
    if not raw_edges:
        return ()

    candidates: list[tuple[tuple[tuple[int, int], tuple[int, int]], ...]] = []
    for k in range(6):
        rot_edges = [(rotate_cw(a[0], a[1], k), rotate_cw(b[0], b[1], k)) for a, b in raw_edges]
        min_q = min(min(a[0], b[0]) for a, b in rot_edges)
        min_r = min(min(a[1], b[1]) for a, b in rot_edges)
        norm = []
        for (aq, ar), (bq, br) in rot_edges:
            pa = (aq - min_q, ar - min_r)
            pb = (bq - min_q, br - min_r)
            norm.append((pa, pb) if pa <= pb else (pb, pa))
        norm.sort()
        candidates.append(tuple(norm))
    return min(candidates)


def sig_from_points(points: list[tuple[int, int]]) -> tuple[str, str]:
    """Compute (start_dir, signature) from consecutive adjacent axial lattice points."""
    if len(points) < 2:
        raise ValueError("至少需要 2 个点才能构成图案")
    delta_to_dir = {delta: idx for idx, delta in enumerate(DELTAS)}
    seg_dirs: list[int] = []
    for (q1, r1), (q2, r2) in zip(points, points[1:]):
        d = delta_to_dir.get((q2 - q1, r2 - r1))
        if d is None:
            raise ValueError(f"点 ({q1},{r1}) -> ({q2},{r2}) 不是相邻六边形格点")
        seg_dirs.append(d)
    start_dir = DIRS[seg_dirs[0]]
    sig = "".join(ANGLES[(b - a) % 6] for a, b in zip(seg_dirs, seg_dirs[1:]))
    return start_dir, sig


def random_pattern(
    segments: int,
    forbidden_sigs: Iterable[str] = (),
    forbidden_shapes: Iterable[tuple] = (),
    start_dir: str | None = None,
    avoid_shape: bool = True,
    max_tries: int = 3000,
    seed: int | None = None,
) -> dict | None:
    """Generate a valid self-avoiding (non-edge-overlapping) pattern with given segment count."""
    if segments < 1 or segments > 40:
        raise ValueError("边数必须在 1 到 40 之间")

    rng = random.Random(seed)
    bad_sigs = set(forbidden_sigs)
    bad_shapes = set(forbidden_shapes) if avoid_shape else set()
    allowed_turns = (0, 1, 2, 4, 5)  # w, e, d, a, q (no 180-degree 's')

    for _ in range(max_tries):
        cur_dir_name = validate_dir(start_dir) if start_dir else rng.choice(DIRS)
        cur_dir = DIR_INDEX[cur_dir_name]
        q, r = 0, 0
        dq, dr = DELTAS[cur_dir]
        nxt = (q + dq, r + dr)
        edge0 = ((q, r), nxt) if (q, r) <= nxt else (nxt, (q, r))
        used_edges = {edge0}
        q, r = nxt
        turns: list[str] = []
        ok = True
        for _ in range(segments - 1):
            candidates = list(allowed_turns)
            rng.shuffle(candidates)
            picked = False
            for t in candidates:
                nd = (cur_dir + t) % 6
                dq, dr = DELTAS[nd]
                np = (q + dq, r + dr)
                edge = ((q, r), np) if (q, r) <= np else (np, (q, r))
                if edge not in used_edges:
                    used_edges.add(edge)
                    turns.append(ANGLES[t])
                    cur_dir = nd
                    q, r = np
                    picked = True
                    break
            if not picked:
                ok = False
                break
        if not ok:
            continue

        sig = "".join(turns)
        if sig in bad_sigs:
            continue
        if avoid_shape and bad_shapes:
            sk = shape_key(cur_dir_name, sig)
            if sk in bad_shapes:
                continue

        pts = points_from(cur_dir_name, sig)
        return {
            "startDir": cur_dir_name,
            "signature": sig,
            "points": [{"q": pq, "r": pr} for pq, pr in pts],
        }
    return None
