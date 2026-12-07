"""Read and update tools/pattern-studio/.env repository configuration."""

from __future__ import annotations

import os
import re
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parent.parent
DEFAULT_ENV_PATH = STUDIO_DIR / ".env"
KEY_REPOS = "PATTERN_STUDIO_REPOS"


def _parse_env_lines(text: str) -> dict[str, str]:
    values: dict[str, str] = {}
    for raw_line in text.splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export "):].strip()
        if "=" not in line:
            continue
        key, val = line.split("=", 1)
        key = key.strip()
        val = val.strip()
        if len(val) >= 2 and ((val[0] == val[-1] == '"') or (val[0] == val[-1] == "'")):
            val = val[1:-1]
        values[key] = val
    return values


def _split_repo_paths(raw: str) -> list[str]:
    parts = [p.strip() for p in re.split(r"[;\n]+", raw) if p.strip()]
    seen: set[str] = set()
    out: list[str] = []
    for p in parts:
        path_obj = Path(p)
        try:
            norm = str(path_obj.resolve()) if path_obj.exists() else os.path.normpath(p)
        except OSError:
            norm = os.path.normpath(p)
        key = os.path.normcase(norm)
        if key not in seen:
            seen.add(key)
            out.append(norm)
    return out


def load_repo_paths(env_path: Path = DEFAULT_ENV_PATH) -> list[str]:
    if env_path.is_file():
        parsed = _parse_env_lines(env_path.read_text(encoding="utf-8-sig"))
        if KEY_REPOS in parsed:
            return _split_repo_paths(parsed[KEY_REPOS])
    env_val = os.environ.get(KEY_REPOS, "")
    if env_val:
        return _split_repo_paths(env_val)
    return []


def save_repo_paths(paths: list[str], env_path: Path = DEFAULT_ENV_PATH) -> list[str]:
    cleaned = _split_repo_paths(";".join(paths))
    joined = ";".join(cleaned)
    new_line = f"{KEY_REPOS}={joined}"

    if env_path.is_file():
        original = env_path.read_text(encoding="utf-8-sig")
        eol = "\r\n" if "\r\n" in original else "\n"
        lines = original.splitlines()
        replaced = False
        out_lines: list[str] = []
        for line in lines:
            stripped = line.strip()
            if not stripped.startswith("#") and "=" in stripped:
                k = stripped.split("=", 1)[0].strip()
                if k == KEY_REPOS:
                    out_lines.append(new_line)
                    replaced = True
                    continue
            out_lines.append(line)
        if not replaced:
            out_lines.append(new_line)
        env_path.write_text(eol.join(out_lines) + eol, encoding="utf-8")
    else:
        env_path.write_text(
            "# Local Hex Casting addon repositories scanned and edited by Pattern Studio.\n"
            + new_line
            + "\n",
            encoding="utf-8",
        )
    return cleaned
