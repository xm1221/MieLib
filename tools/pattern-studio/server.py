#!/usr/bin/env python3
"""Local HTTP server for MieLib Pattern Studio (127.0.0.1 only, Python stdlib)."""

from __future__ import annotations

import argparse
import json
import mimetypes
import os
import subprocess
import sys
import threading
import webbrowser
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import unquote, urlparse

STUDIO_DIR = Path(__file__).resolve().parent
if str(STUDIO_DIR) not in sys.path:
    sys.path.insert(0, str(STUDIO_DIR))

from core.env_config import DEFAULT_ENV_PATH, load_repo_paths, save_repo_paths, storage_description
from core.hexmath import random_pattern
from core.planner import apply_plan, build_plan
from core.profiles import RepoProfile, discover_nearby_repos, inspect_repo, load_profiles
from core.scanner import check_pattern, scan_all, serialize_patterns

STATIC_DIR = STUDIO_DIR / "static"


def _norm_repo_key(raw: str) -> str:
    p = Path(raw)
    try:
        resolved = str(p.resolve()) if p.exists() else os.path.normpath(raw)
    except OSError:
        resolved = os.path.normpath(raw)
    return os.path.normcase(resolved)


def _stat_ns(path: Path) -> int:
    try:
        return path.stat().st_mtime_ns
    except OSError:
        return -1


class StudioState:
    def __init__(self, env_path: Path = DEFAULT_ENV_PATH) -> None:
        self.env_path = env_path
        self.lock = threading.Lock()
        self.repo_paths: list[str] = []
        self.profiles: list[RepoProfile] = []
        self.patterns: list[dict] = []
        self.serialized_patterns: list[dict] = []
        self.forbidden_sigs: set[str] = set()
        self.forbidden_shapes: set[tuple] = set()
        self._watched_mtimes: dict[Path, int] = {}
        self._watched_env_repos: list[str] = []
        self.reload()

    def reload(self) -> None:
        self.repo_paths = load_repo_paths(self.env_path)
        self._watched_env_repos = list(self.repo_paths)
        self.profiles = load_profiles(self.repo_paths)
        self.patterns = scan_all(self.profiles)
        self.serialized_patterns = serialize_patterns(self.patterns)
        self.forbidden_sigs = {p["signature"] for p in self.patterns}
        self.forbidden_shapes = {p["shapeTuple"] for p in self.patterns}

        watched: dict[Path, int] = {self.env_path: _stat_ns(self.env_path)}
        for prof in self.profiles:
            if not prof.exists:
                continue
            root = Path(prof.root)
            for rel in (prof.actions_file, prof.tags_file, *prof.langs.values()):
                if rel:
                    p = root / rel
                    watched[p] = _stat_ns(p)
        self._watched_mtimes = watched

    def ensure_fresh(self) -> None:
        """Reload if env config or any watched source/lang/tag file changed."""
        if not self._watched_mtimes:
            self.reload()
            return
        if load_repo_paths(self.env_path) != self._watched_env_repos:
            self.reload()
            return
        for p, old_ns in self._watched_mtimes.items():
            if _stat_ns(p) != old_ns:
                self.reload()
                return

    def get_profile(self, project_id: str) -> RepoProfile:
        for p in self.profiles:
            if p.id == project_id:
                return p
        raise ValueError(f"未找到项目：{project_id}")


def pick_local_folder(initial_dir: str = "") -> str:
    """Open native OS folder picker in a dedicated subprocess (Tk-thread-safe)."""
    script = (
        "import sys, tkinter as tk\n"
        "from tkinter import filedialog\n"
        "root = tk.Tk()\n"
        "root.withdraw()\n"
        "root.attributes('-topmost', True)\n"
        "init = sys.argv[1] if len(sys.argv) > 1 and sys.argv[1] else None\n"
        "path = filedialog.askdirectory(title='选择咒法附属仓库根目录', initialdir=init)\n"
        "root.destroy()\n"
        "print(path or '', end='')\n"
    )
    proc = subprocess.run(
        [sys.executable, "-c", script, initial_dir],
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=180,
    )
    if proc.returncode != 0:
        raise RuntimeError(proc.stderr.strip() or "无法打开系统文件夹选择器")
    return proc.stdout.strip()


def make_handler(state: StudioState):
    class Handler(BaseHTTPRequestHandler):
        server_version = "MieLibPatternStudio/1.1"

        def log_message(self, format: str, *args) -> None:
            sys.stderr.write(f"[pattern-studio] {self.address_string()} - {format % args}\n")

        def _send_json(self, code: int, data: dict) -> None:
            body = json.dumps(data, ensure_ascii=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _read_json(self) -> dict:
            length = int(self.headers.get("Content-Length", "0") or "0")
            if length <= 0:
                return {}
            raw = self.rfile.read(length)
            return json.loads(raw.decode("utf-8"))

        def _serve_static(self, rel_path: str) -> None:
            rel = rel_path.lstrip("/") or "index.html"
            target = (STATIC_DIR / rel).resolve()
            try:
                target.relative_to(STATIC_DIR.resolve())
            except ValueError:
                self.send_error(HTTPStatus.FORBIDDEN)
                return
            if not target.is_file():
                self.send_error(HTTPStatus.NOT_FOUND)
                return
            ctype, _ = mimetypes.guess_type(str(target))
            if target.suffix == ".js":
                ctype = "application/javascript; charset=utf-8"
            elif target.suffix in (".html", ".css", ".svg", ".json"):
                ctype = f"{ctype or 'text/plain'}; charset=utf-8"
            data = target.read_bytes()
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", ctype or "application/octet-stream")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

        def _snapshot_payload(self) -> dict:
            return {
                "envPath": storage_description(state.env_path),
                "repos": state.repo_paths,
                "profiles": [p.to_dict() for p in state.profiles],
                "count": len(state.serialized_patterns),
                "patterns": state.serialized_patterns,
            }

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = unquote(parsed.path)

            if path == "/" or path == "/index.html":
                self._serve_static("index.html")
                return
            if path.startswith("/static/"):
                self._serve_static(path[len("/static/"):])
                return

            with state.lock:
                if path == "/api/bootstrap":
                    state.ensure_fresh()
                    self._send_json(HTTPStatus.OK, self._snapshot_payload())
                    return
                if path == "/api/projects":
                    state.ensure_fresh()
                    self._send_json(
                        HTTPStatus.OK,
                        {
                            "envPath": storage_description(state.env_path),
                            "repos": state.repo_paths,
                            "profiles": [p.to_dict() for p in state.profiles],
                        },
                    )
                    return
                if path == "/api/patterns":
                    state.ensure_fresh()
                    self._send_json(
                        HTTPStatus.OK,
                        {
                            "count": len(state.serialized_patterns),
                            "patterns": state.serialized_patterns,
                        },
                    )
                    return
                if path == "/api/discover-repos":
                    state.ensure_fresh()
                    candidates = discover_nearby_repos(state.repo_paths)
                    self._send_json(HTTPStatus.OK, {"candidates": candidates})
                    return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": f"Unknown route: {path}"})

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = unquote(parsed.path)
            try:
                payload = self._read_json()
            except Exception as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": f"无效的 JSON 请求：{exc}"})
                return

            try:
                if path == "/api/pick-folder":
                    initial = str(payload.get("initialDir", "")).strip()
                    picked = pick_local_folder(initial)
                    if not picked:
                        self._send_json(HTTPStatus.OK, {"cancelled": True, "path": ""})
                        return
                    prof = inspect_repo(picked)
                    self._send_json(
                        HTTPStatus.OK,
                        {"cancelled": False, "path": prof.root, "profile": prof.to_dict()},
                    )
                    return

                with state.lock:
                    if path == "/api/reload":
                        state.reload()
                        self._send_json(HTTPStatus.OK, self._snapshot_payload())
                        return

                    if path == "/api/inspect-repo":
                        raw_path = str(payload.get("path", "")).strip()
                        if not raw_path:
                            raise ValueError("请输入仓库路径")
                        prof = inspect_repo(raw_path)
                        self._send_json(HTTPStatus.OK, {"profile": prof.to_dict()})
                        return

                    if path == "/api/add-repo":
                        raw_path = str(payload.get("path", "")).strip()
                        if not raw_path:
                            raise ValueError("请输入仓库路径")
                        p = Path(raw_path)
                        if not p.is_dir():
                            raise ValueError(f"文件夹不存在：{raw_path}")
                        resolved = str(p.resolve())
                        save_repo_paths([*state.repo_paths, resolved], state.env_path)
                        state.reload()
                        self._send_json(HTTPStatus.OK, self._snapshot_payload())
                        return

                    if path == "/api/remove-repo":
                        raw_path = str(payload.get("path", "")).strip()
                        target_key = _norm_repo_key(raw_path)
                        kept = [r for r in state.repo_paths if _norm_repo_key(r) != target_key]
                        save_repo_paths(kept, state.env_path)
                        state.reload()
                        self._send_json(HTTPStatus.OK, self._snapshot_payload())
                        return

                    if path == "/api/projects":
                        repos = payload.get("repos")
                        if not isinstance(repos, list):
                            raise ValueError("repos 必须是字符串列表")
                        save_repo_paths([str(r) for r in repos], state.env_path)
                        state.reload()
                        self._send_json(HTTPStatus.OK, self._snapshot_payload())
                        return

                    if path == "/api/check":
                        state.ensure_fresh()
                        res = check_pattern(
                            str(payload.get("startDir", "EAST")),
                            str(payload.get("signature", "")),
                            state.patterns,
                            is_great_spell=bool(payload.get("isGreatSpell", False)),
                            exclude_full_id=payload.get("excludeFullId") or None,
                            exclude_project_id=payload.get("excludeProjectId") or None,
                        )
                        self._send_json(HTTPStatus.OK, res)
                        return

                    if path == "/api/random":
                        state.ensure_fresh()
                        segments = int(payload.get("segments", 6))
                        start_dir = payload.get("startDir") or None
                        avoid_shape = bool(payload.get("avoidShape", True))
                        gen = random_pattern(
                            segments,
                            forbidden_sigs=state.forbidden_sigs,
                            forbidden_shapes=state.forbidden_shapes if avoid_shape else (),
                            start_dir=start_dir,
                            avoid_shape=avoid_shape,
                        )
                        if gen is None:
                            raise ValueError("未能在限定次数内找到未占用图案，请尝试增减边数或关闭同形避让")
                        check = check_pattern(
                            gen["startDir"],
                            gen["signature"],
                            state.patterns,
                            is_great_spell=bool(payload.get("isGreatSpell", False)),
                            exclude_full_id=payload.get("excludeFullId") or None,
                            exclude_project_id=payload.get("excludeProjectId") or None,
                        )
                        self._send_json(HTTPStatus.OK, {**gen, "check": check})
                        return

                    if path == "/api/preview":
                        state.reload()
                        prof = state.get_profile(str(payload.get("projectId", "")))
                        plan = build_plan(prof, state.profiles, payload)
                        self._send_json(HTTPStatus.OK, plan)
                        return

                    if path == "/api/apply":
                        state.reload()
                        prof = state.get_profile(str(payload.get("projectId", "")))
                        result = apply_plan(
                            prof,
                            state.profiles,
                            payload,
                            expected_hashes=payload.get("expectedHashes"),
                        )
                        state.reload()
                        self._send_json(
                            HTTPStatus.OK,
                            {**result, "snapshot": self._snapshot_payload()},
                        )
                        return

                    self._send_json(HTTPStatus.NOT_FOUND, {"error": f"Unknown route: {path}"})
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            except Exception as exc:
                self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": f"服务器内部错误：{exc}"})

    return Handler


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="MieLib Pattern Studio local web server")
    parser.add_argument("--host", default="127.0.0.1", help="Bind host (default 127.0.0.1)")
    parser.add_argument("--port", type=int, default=8765, help="Bind port (default 8765)")
    parser.add_argument("--env", default=str(DEFAULT_ENV_PATH), help="Path to .env file")
    parser.add_argument("--no-browser", action="store_true", help="Do not auto-open browser")
    args = parser.parse_args(argv)

    if args.host not in ("127.0.0.1", "localhost", "::1"):
        print("安全限制：Pattern Studio 仅允许绑定本地回环地址 (127.0.0.1 / localhost)", file=sys.stderr)
        return 2

    state = StudioState(Path(args.env))
    httpd = ThreadingHTTPServer((args.host, args.port), make_handler(state))
    url = f"http://{args.host}:{httpd.server_port}"
    print(f"MieLib Pattern Studio listening on {url}")
    print(f"Loaded {len(state.profiles)} repo(s), {len(state.patterns)} pattern(s) from {storage_description(state.env_path)}")

    if not args.no_browser:
        threading.Timer(0.4, lambda: webbrowser.open(url)).start()

    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nShutting down...")
    finally:
        httpd.server_close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
