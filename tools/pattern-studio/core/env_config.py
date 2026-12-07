"""Read and update repository paths from OS environment variable, optional .env file, or Windows HKCU env."""

from __future__ import annotations

import os
import re
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parent.parent
DEFAULT_ENV_PATH = STUDIO_DIR / ".env"
KEY_REPOS = "PATTERN_STUDIO_REPOS"
KEY_ENV_FILE = "PATTERN_STUDIO_ENV"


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


def _read_windows_user_env(name: str) -> str | None:
    if os.name != "nt":
        return None
    try:
        import winreg

        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Environment", 0, winreg.KEY_READ) as key:
            val, _ = winreg.QueryValueEx(key, name)
            return str(val)
    except OSError:
        return None


def _write_windows_user_env(name: str, value: str) -> bool:
    if os.name != "nt":
        return False
    try:
        import ctypes
        import winreg

        with winreg.OpenKey(
            winreg.HKEY_CURRENT_USER, r"Environment", 0, winreg.KEY_SET_VALUE
        ) as key:
            winreg.SetValueEx(key, name, 0, winreg.REG_SZ, value)
        # Notify Explorer / new shells that user environment variables changed.
        ctypes.windll.user32.SendMessageTimeoutW(0xFFFF, 0x001A, 0, "Environment", 0x0002, 1000, None)
        return True
    except OSError:
        return False


def _resolve_custom_env_file(env_path: Path) -> Path | None:
    if env_path != DEFAULT_ENV_PATH:
        return env_path
    ext = os.environ.get(KEY_ENV_FILE, "").strip()
    if ext:
        return Path(ext)
    if DEFAULT_ENV_PATH.is_file():
        return DEFAULT_ENV_PATH
    return None


def storage_description(env_path: Path = DEFAULT_ENV_PATH) -> str:
    target = _resolve_custom_env_file(env_path)
    if target is not None:
        return str(target)
    if os.name == "nt":
        return f"Windows 用户环境变量 {KEY_REPOS}"
    return f"环境变量 {KEY_REPOS}"


def load_repo_paths(env_path: Path = DEFAULT_ENV_PATH) -> list[str]:
    target = _resolve_custom_env_file(env_path)
    if target is not None:
        if target.is_file():
            parsed = _parse_env_lines(target.read_text(encoding="utf-8-sig"))
            if KEY_REPOS in parsed:
                return _split_repo_paths(parsed[KEY_REPOS])
        if env_path != DEFAULT_ENV_PATH:
            return []

    win_val = _read_windows_user_env(KEY_REPOS)
    if win_val is not None:
        return _split_repo_paths(win_val)

    env_val = os.environ.get(KEY_REPOS, "")
    if env_val:
        return _split_repo_paths(env_val)
    return []


def save_repo_paths(paths: list[str], env_path: Path = DEFAULT_ENV_PATH) -> list[str]:
    cleaned = _split_repo_paths(";".join(paths))
    joined = ";".join(cleaned)

    target = _resolve_custom_env_file(env_path)
    if target is None:
        os.environ[KEY_REPOS] = joined
        if _write_windows_user_env(KEY_REPOS, joined):
            return cleaned
        target = DEFAULT_ENV_PATH

    new_line = f"{KEY_REPOS}={joined}"
    if target.is_file():
        original = target.read_text(encoding="utf-8-sig")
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
        target.write_text(eol.join(out_lines) + eol, encoding="utf-8")
    else:
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(
            "# Local Hex Casting addon repositories scanned and edited by Pattern Studio.\n"
            + new_line
            + "\n",
            encoding="utf-8",
        )
    return cleaned
