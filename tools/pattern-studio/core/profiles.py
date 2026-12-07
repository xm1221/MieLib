"""Auto-detect addon repository profiles (modid, action registry, lang files, action tags)."""

from __future__ import annotations

import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path

SKIP_DIRS = {".git", ".gradle", ".idea", "build", "bin", "out", "run", "node_modules", ".hexdoc"}


def strip_kt_java_comments(text: str) -> str:
    """Strip // and /* ... */ comments while preserving string literals."""
    out: list[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch in ('"', "'"):
            quote = ch
            out.append(ch)
            i += 1
            while i < n:
                c = text[i]
                out.append(c)
                if c == "\\" and i + 1 < n:
                    out.append(text[i + 1])
                    i += 2
                    continue
                i += 1
                if c == quote:
                    break
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                if text[i] == "\n":
                    out.append("\n")
                i += 1
            i += 2
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def _walk_source_files(root: Path, suffixes: tuple[str, ...]) -> list[Path]:
    results: list[Path] = []
    for base_name in ("common/src/main", "src/main"):
        base = root / base_name
        if not base.is_dir():
            continue
        for dirpath, dirnames, filenames in os.walk(base):
            dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
            for fn in filenames:
                if fn.endswith(suffixes):
                    results.append(Path(dirpath) / fn)
    return sorted(results)


def detect_modid(root: Path) -> str | None:
    for rel in (
        "fabric/src/main/resources/fabric.mod.json",
        "src/main/resources/fabric.mod.json",
    ):
        p = root / rel
        if p.is_file():
            try:
                data = json.loads(p.read_text(encoding="utf-8-sig"))
                if isinstance(data.get("id"), str) and data["id"].strip():
                    return data["id"].strip()
            except Exception:
                pass

    for rel in (
        "forge/src/main/resources/META-INF/mods.toml",
        "src/main/resources/META-INF/mods.toml",
    ):
        p = root / rel
        if p.is_file():
            m = re.search(r'^\s*modId\s*=\s*["\']([^"\']+)["\']', p.read_text(encoding="utf-8-sig"), re.M)
            if m:
                return m.group(1).strip()

    gp = root / "gradle.properties"
    if gp.is_file():
        text = gp.read_text(encoding="utf-8-sig")
        for key in ("mod_id", "modid", "archives_base_name"):
            m = re.search(rf'^\s*{key}\s*=\s*([^\s#]+)', text, re.M)
            if m:
                return m.group(1).strip()
    return None


def detect_actions_registry(root: Path) -> dict:
    files = _walk_source_files(root, (".kt", ".java"))
    candidates: list[tuple[int, str, Path, str]] = []
    for f in files:
        if any(bad in f.name for bad in ("Test", "Mixin", "Helper", "Registrar", "Lookup", "Codec")):
            continue
        try:
            raw = f.read_text(encoding="utf-8-sig")
        except Exception:
            continue
        code = strip_kt_java_comments(raw)
        if f.suffix == ".kt":
            has_make_call = bool(re.search(r'\bmake\s*\(\s*"[^"]+"\s*,\s*HexDir\.', code))
            has_from_angles = bool(re.search(r'\bHexPattern\.fromAngles\b', code))
            has_make_def = bool(re.search(r'\b(?:private\s+)?fun\s+make\s*\(', code))
            if has_make_call or (has_from_angles and has_make_def):
                score = 100 if "Actions" in f.name else 80
                candidates.append((score, "kt-make", f, raw))
        elif f.suffix == ".java":
            if "ActionRegistryHelper.register(" in code:
                score = 95 if "Action" in f.name else 75
                candidates.append((score, "java-helper", f, raw))
            elif "HexActions.REGISTRY" in code and re.search(r'\bvoid\s+register\s*\(', code):
                score = 90 if "Actions" in f.name else 70
                candidates.append((score, "java-register", f, raw))

    if not candidates:
        return {
            "actions_file": None,
            "actions_style": None,
            "actions_class": None,
            "actions_package": None,
        }

    candidates.sort(key=lambda item: (-item[0], str(item[2])))
    _, style, path, raw = candidates[0]
    pkg_m = re.search(r'^\s*package\s+([A-Za-z0-9_.]+)', raw, re.M)
    pkg = pkg_m.group(1) if pkg_m else None
    cls_m = re.search(r'\b(?:object|class)\s+([A-Za-z0-9_]+)', raw)
    cls = cls_m.group(1) if cls_m else path.stem
    return {
        "actions_file": str(path.relative_to(root)).replace("\\", "/"),
        "actions_style": style,
        "actions_class": cls,
        "actions_package": pkg,
    }


def detect_langs(root: Path, modid: str | None) -> dict:
    if not modid:
        return {"lang_dir": None, "lang_format": None, "langs": {}, "page_key_template": None}

    lang_dir: Path | None = None
    for base in ("common/src/main/resources/assets", "src/main/resources/assets"):
        cand = root / base / modid / "lang"
        if cand.is_dir():
            lang_dir = cand
            break
    if lang_dir is None:
        return {"lang_dir": None, "lang_format": None, "langs": {}, "page_key_template": None}

    flatten_files = {p.name[:-len(".flatten.json5")]: p for p in lang_dir.glob("*.flatten.json5")}
    json_files = {p.name[:-len(".json")]: p for p in lang_dir.glob("*.json")}

    if flatten_files:
        lang_format = "flatten.json5"
        selected = flatten_files
    elif json_files:
        lang_format = "json"
        selected = json_files
    else:
        return {
            "lang_dir": str(lang_dir.relative_to(root)).replace("\\", "/"),
            "lang_format": None,
            "langs": {},
            "page_key_template": None,
        }

    ordered_keys = [k for k in ("en_us", "zh_cn", "lzh") if k in selected]
    for k in sorted(selected):
        if k not in ordered_keys:
            ordered_keys.append(k)
    langs = {k: str(selected[k].relative_to(root)).replace("\\", "/") for k in ordered_keys}

    page_tpl = _detect_page_template(selected.get("en_us") or next(iter(selected.values())), modid, lang_format)
    return {
        "lang_dir": str(lang_dir.relative_to(root)).replace("\\", "/"),
        "lang_format": lang_format,
        "langs": langs,
        "page_key_template": page_tpl,
    }


def _detect_page_template(sample_file: Path, modid: str, lang_format: str) -> str:
    try:
        text = sample_file.read_text(encoding="utf-8-sig")
    except Exception:
        return f"{modid}.page.{{id}}"

    if lang_format == "json":
        if f'"{modid}.page.' in text:
            return f"{modid}.page.{{id}}"
        if f'"{modid}.advice.' in text:
            return f"{modid}.advice.{{id}}"
        if '"hexcasting.page.' in text:
            return "hexcasting.page.{id}"
        return f"{modid}.page.{{id}}"

    # flatten.json5
    if re.search(r'\bbook\s*:\s*\{', text) and re.search(r'\bpage\s*:\s*\{', text):
        if re.search(r'\bpatterns\s*:\s*\{', text):
            return f"{modid}.book.patterns.spells.{{id}}"
        return f"{modid}.book.page.{{id}}"
    return f"{modid}.page.{{id}}"


def detect_tags(root: Path, actions_style: str | None) -> dict:
    files = _walk_source_files(root, (".kt",))
    tag_file: Path | None = None
    raw = ""
    for f in files:
        if "ActionTags" in f.name or "ActionTag" in f.name:
            tag_file = f
            raw = f.read_text(encoding="utf-8-sig")
            break
    if tag_file is None:
        return {
            "tags_file": None,
            "tags_writable": False,
            "tags_reason": "未找到 ActionTags.kt 文件",
        }

    rel = str(tag_file.relative_to(root)).replace("\\", "/")
    if actions_style != "kt-make":
        return {
            "tags_file": rel,
            "tags_writable": False,
            "tags_reason": f"当前注册风格 ({actions_style}) 无 Kotlin RegistrarEntry 属性，卓越法术将仅生成参考片段",
        }

    code = strip_kt_java_comments(raw)
    if code.count("{") != code.count("}"):
        return {
            "tags_file": rel,
            "tags_writable": False,
            "tags_reason": "ActionTags.kt 大括号不平衡，写入时将输出代码片段避免破坏文件",
        }
    if not re.search(r'\barrayOf\s*(?:<(?:[^<>]|<[^<>]*>)*>)?\s*\(', code):
        return {
            "tags_file": rel,
            "tags_writable": False,
            "tags_reason": "ActionTags.kt 中没有活动的 arrayOf(...)（可能被注释），写入时将输出代码片段",
        }
    return {
        "tags_file": rel,
        "tags_writable": True,
        "tags_reason": "可自动追加到 arrayOf(...)",
    }


@dataclass
class RepoProfile:
    id: str
    name: str
    root: str
    exists: bool
    modid: str | None
    actions_file: str | None
    actions_style: str | None
    actions_class: str | None
    actions_package: str | None
    lang_dir: str | None
    lang_format: str | None
    langs: dict[str, str] = field(default_factory=dict)
    page_key_template: str | None = None
    tags_file: str | None = None
    tags_writable: bool = False
    tags_reason: str = ""

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "name": self.name,
            "root": self.root,
            "exists": self.exists,
            "modid": self.modid,
            "actions_file": self.actions_file,
            "actions_style": self.actions_style,
            "actions_class": self.actions_class,
            "actions_package": self.actions_package,
            "lang_dir": self.lang_dir,
            "lang_format": self.lang_format,
            "langs": self.langs,
            "page_key_template": self.page_key_template,
            "tags_file": self.tags_file,
            "tags_writable": self.tags_writable,
            "tags_reason": self.tags_reason,
        }


def inspect_repo(repo_root: str | Path) -> RepoProfile:
    root = Path(repo_root).resolve() if Path(repo_root).exists() else Path(repo_root)
    name = root.name or str(root)
    if not root.is_dir():
        return RepoProfile(
            id=name.lower().replace(" ", "_"),
            name=name,
            root=str(repo_root),
            exists=False,
            modid=None,
            actions_file=None,
            actions_style=None,
            actions_class=None,
            actions_package=None,
            lang_dir=None,
            lang_format=None,
            tags_reason="目录不存在",
        )

    modid = detect_modid(root)
    act = detect_actions_registry(root)
    lang = detect_langs(root, modid)
    tags = detect_tags(root, act["actions_style"])
    pid = modid or name.lower().replace(" ", "_")

    return RepoProfile(
        id=pid,
        name=name,
        root=str(root),
        exists=True,
        modid=modid,
        actions_file=act["actions_file"],
        actions_style=act["actions_style"],
        actions_class=act["actions_class"],
        actions_package=act["actions_package"],
        lang_dir=lang["lang_dir"],
        lang_format=lang["lang_format"],
        langs=lang["langs"],
        page_key_template=lang["page_key_template"],
        tags_file=tags["tags_file"],
        tags_writable=tags["tags_writable"],
        tags_reason=tags["tags_reason"],
    )


def load_profiles(repo_paths: list[str]) -> list[RepoProfile]:
    profiles: list[RepoProfile] = []
    used_ids: set[str] = set()
    for path in repo_paths:
        prof = inspect_repo(path)
        base_id = prof.id
        idx = 2
        while prof.id in used_ids:
            prof.id = f"{base_id}_{idx}"
            idx += 1
        used_ids.add(prof.id)
        profiles.append(prof)
    return profiles


def extract_tagged_consts(profile: RepoProfile) -> set[str]:
    """Return constant names referenced inside active arrayOf(...) of ActionTags.kt."""
    if not profile.exists or not profile.tags_file or not profile.actions_class:
        return set()
    p = Path(profile.root) / profile.tags_file
    if not p.is_file():
        return set()
    try:
        code = strip_kt_java_comments(p.read_text(encoding="utf-8-sig"))
    except Exception:
        return set()
    pat = re.compile(rf'\b{re.escape(profile.actions_class)}\s*\.\s*([A-Za-z0-9_]+)\b')
    return {m.group(1) for m in pat.finditer(code)}


def discover_nearby_repos(existing_paths: list[str]) -> list[dict]:
    """Scan sibling directories of configured repos for unadded Hex Casting addon repos."""
    def norm_key(raw: str) -> str:
        p = Path(raw)
        try:
            s = str(p.resolve()) if p.exists() else os.path.normpath(raw)
        except OSError:
            s = os.path.normpath(raw)
        return os.path.normcase(s)

    norm_existing = {norm_key(p) for p in existing_paths}
    parent_dirs: list[Path] = []
    seen_parents: set[str] = set()
    for raw in existing_paths:
        p = Path(raw)
        parent = p.parent
        key = str(parent).lower() if os.name == "nt" else str(parent)
        if parent.is_dir() and key not in seen_parents:
            seen_parents.add(key)
            parent_dirs.append(parent)

    candidates: list[dict] = []
    seen_cand: set[str] = set()
    for parent in parent_dirs:
        try:
            children = sorted(parent.iterdir(), key=lambda x: x.name.lower())
        except Exception:
            continue
        for child in children:
            if not child.is_dir() or child.name.startswith("."):
                continue
            key_c = norm_key(str(child))
            if key_c in norm_existing or key_c in seen_cand:
                continue
            seen_cand.add(key_c)
            # Fast precheck before full inspection
            has_meta = (
                (child / "fabric/src/main/resources/fabric.mod.json").is_file()
                or (child / "forge/src/main/resources/META-INF/mods.toml").is_file()
                or (child / "src/main/resources/fabric.mod.json").is_file()
            )
            if not has_meta:
                continue
            prof = inspect_repo(child)
            if prof.actions_file:
                candidates.append(
                    {
                        "root": prof.root,
                        "name": prof.name,
                        "modid": prof.modid,
                        "actions_style": prof.actions_style,
                        "lang_format": prof.lang_format,
                    }
                )
    return candidates

