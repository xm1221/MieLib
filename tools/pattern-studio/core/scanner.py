"""Scan local addon repositories for registered Hex patterns, lang texts, and conflicts."""

from __future__ import annotations

import json
import re
from pathlib import Path

from .hexmath import (
    DIRS,
    points_from,
    shape_key,
    undirected_edges,
    validate_dir,
    validate_signature,
)
from .profiles import RepoProfile, extract_tagged_consts
from .writers import (
    find_matching_paren,
    iter_code_spans,
    split_top_level_args,
    unquote_string_literal,
)
from .writers.lang_flatten import get_flatten_value, parse_flatten_tree

KT_MAKE_CALL_RE = re.compile(
    r'\bval\s+([A-Za-z0-9_]+)(?:\s*:[^=]+)?\s*=\s*make\s*\('
)
JAVA_HELP_CALL_RE = re.compile(r'ActionRegistryHelper\.register\s*\(')
JAVA_REG_CALL_RE = re.compile(r'(?<![.\w])register\s*\(')
HEXDIR_ARG_RE = re.compile(r'^HexDir\.([A-Z_]+)$')


def _load_lang_snapshots(profile: RepoProfile) -> dict[str, dict]:
    """Load parsed lang maps per lang code once per profile."""
    snapshots: dict[str, dict] = {}
    if not profile.exists or not profile.langs:
        return snapshots
    for code, rel in profile.langs.items():
        p = Path(profile.root) / rel
        if not p.is_file():
            continue
        try:
            raw = p.read_text(encoding="utf-8-sig")
            if profile.lang_format == "json":
                snapshots[code] = {"kind": "json", "data": json.loads(raw)}
            elif profile.lang_format == "flatten.json5":
                snapshots[code] = {"kind": "flatten", "tree": parse_flatten_tree(raw)}
        except Exception:
            continue
    return snapshots


def _lookup_lang_entry(
    snap: dict,
    modid: str,
    pat_id: str,
    page_tpl: str | None,
) -> dict[str, str | None]:
    action_key = f"hexcasting.action.{modid}:{pat_id}"
    candidate_page_keys: list[str] = []
    if page_tpl and page_tpl.strip():
        candidate_page_keys.append(page_tpl.strip().replace("{modid}", modid).replace("{id}", pat_id))
    for fallback in (
        f"{modid}.page.{pat_id}",
        f"{modid}.advice.{pat_id}",
        f"{modid}.book.page.{pat_id}",
        f"hexcasting.page.{pat_id}",
    ):
        if fallback not in candidate_page_keys:
            candidate_page_keys.append(fallback)

    name_val = ""
    page_val = ""
    matched_page_key: str | None = candidate_page_keys[0] if candidate_page_keys else None

    if snap.get("kind") == "json":
        data: dict = snap["data"]
        if isinstance(data.get(action_key), str):
            name_val = data[action_key]
        for pk in candidate_page_keys:
            if isinstance(data.get(pk), str):
                page_val = data[pk]
                matched_page_key = pk
                break
    elif snap.get("kind") == "flatten":
        tree: dict = snap["tree"]
        got_name = get_flatten_value(tree, ["hexcasting", "action", f"{modid}:"], pat_id)
        if got_name is not None:
            name_val = got_name
        for pk in candidate_page_keys:
            if pk.endswith("." + pat_id):
                prefix_parts = pk[: -(len(pat_id) + 1)].split(".")
                leaf = pat_id
            else:
                parts = pk.split(".")
                prefix_parts, leaf = parts[:-1], parts[-1]
            got_page = get_flatten_value(tree, prefix_parts, leaf)
            if got_page is not None:
                page_val = got_page
                matched_page_key = pk
                break

    return {"name": name_val, "page": page_val, "pageKey": matched_page_key}


def _extract_calls(raw: str, style: str) -> list[dict]:
    mask = iter_code_spans(raw)
    out: list[dict] = []

    if style == "kt-make":
        for m in KT_MAKE_CALL_RE.finditer(raw):
            if not mask[m.start()]:
                continue
            open_p = raw.index("(", m.start())
            try:
                close_p = find_matching_paren(raw, open_p)
            except ValueError:
                continue
            args = split_top_level_args(raw, open_p, close_p)
            if len(args) < 3:
                continue
            pat_id = unquote_string_literal(args[0][0])
            dir_m = HEXDIR_ARG_RE.match(args[1][0].strip())
            sig = unquote_string_literal(args[2][0])
            if pat_id is None or not dir_m or sig is None:
                continue
            op_expr = args[3][0].strip() if len(args) >= 4 else ""
            after = raw[close_p + 1 :].lstrip()
            editable = len(args) == 4 and not after.startswith("{")
            out.append(
                {
                    "id": pat_id,
                    "constName": m.group(1),
                    "startDir": dir_m.group(1),
                    "signature": sig,
                    "opExpr": op_expr,
                    "editable": editable,
                    "pos": m.start(),
                }
            )
    elif style == "java-helper":
        for m in JAVA_HELP_CALL_RE.finditer(raw):
            if not mask[m.start()]:
                continue
            open_p = raw.index("(", m.start())
            try:
                close_p = find_matching_paren(raw, open_p)
            except ValueError:
                continue
            args = split_top_level_args(raw, open_p, close_p)
            if len(args) != 5:
                continue
            pat_id = unquote_string_literal(args[1][0])
            sig = unquote_string_literal(args[2][0])
            dir_m = HEXDIR_ARG_RE.match(args[3][0].strip())
            if pat_id is None or sig is None or not dir_m:
                continue
            out.append(
                {
                    "id": pat_id,
                    "constName": "",
                    "startDir": dir_m.group(1),
                    "signature": sig,
                    "opExpr": args[4][0].strip(),
                    "editable": True,
                    "pos": m.start(),
                }
            )
    elif style == "java-register":
        for m in JAVA_REG_CALL_RE.finditer(raw):
            if not mask[m.start()]:
                continue
            open_p = raw.index("(", m.start())
            try:
                close_p = find_matching_paren(raw, open_p)
            except ValueError:
                continue
            args = split_top_level_args(raw, open_p, close_p)
            if len(args) != 4:
                continue
            pat_id = unquote_string_literal(args[0][0])
            sig = unquote_string_literal(args[1][0])
            dir_m = HEXDIR_ARG_RE.match(args[2][0].strip())
            if pat_id is None or sig is None or not dir_m:
                continue
            out.append(
                {
                    "id": pat_id,
                    "constName": "",
                    "startDir": dir_m.group(1),
                    "signature": sig,
                    "opExpr": args[3][0].strip(),
                    "editable": True,
                    "pos": m.start(),
                }
            )
    return out


def scan_profile(profile: RepoProfile) -> list[dict]:
    if not profile.exists or not profile.actions_file or not profile.actions_style:
        return []
    path = Path(profile.root) / profile.actions_file
    if not path.is_file():
        return []

    raw = path.read_text(encoding="utf-8-sig")
    calls = _extract_calls(raw, profile.actions_style)
    tagged_consts = extract_tagged_consts(profile)
    lang_snaps = _load_lang_snapshots(profile)
    modid = profile.modid or profile.id

    records: list[dict] = []
    for call in calls:
        line_no = raw[: call["pos"]].count("\n") + 1
        try:
            start_dir = validate_dir(call["startDir"])
            sig = validate_signature(call["signature"])
            sk = shape_key(start_dir, sig)
        except ValueError:
            continue

        langs_out: dict[str, dict] = {}
        display_name = ""
        for code, snap in lang_snaps.items():
            entry = _lookup_lang_entry(snap, modid, call["id"], profile.page_key_template)
            langs_out[code] = entry
        for pref in ("zh_cn", "en_us", "lzh"):
            if pref in langs_out and langs_out[pref]["name"]:
                display_name = langs_out[pref]["name"]
                break

        const_name = call["constName"]
        records.append(
            {
                "id": call["id"],
                "fullId": f"{modid}:{call['id']}",
                "modid": modid,
                "projectId": profile.id,
                "projectName": profile.name,
                "constName": const_name,
                "opExpr": call["opExpr"],
                "editable": call["editable"],
                "isGreatSpell": bool(const_name and const_name in tagged_consts),
                "startDir": start_dir,
                "signature": sig,
                "shapeTuple": sk,
                "shapeKey": repr(sk),
                "displayName": display_name,
                "langs": langs_out,
                "source": f"{profile.actions_file}:{line_no}",
            }
        )
    return records


def scan_all(profiles: list[RepoProfile]) -> list[dict]:
    all_records: list[dict] = []
    for prof in profiles:
        all_records.extend(scan_profile(prof))
    return all_records


def serialize_patterns(patterns: list[dict]) -> list[dict]:
    """Return JSON-safe pattern dicts with canonicalShape for instant client matching."""
    out: list[dict] = []
    for p in patterns:
        item = {k: v for k, v in p.items() if k != "shapeTuple"}
        sk = p.get("shapeTuple") or ()
        item["canonicalShape"] = ";".join(f"{a[0]},{a[1]}-{b[0]},{b[1]}" for a, b in sk)
        out.append(item)
    return out


def check_pattern(
    start_dir: str,
    sig: str,
    existing: list[dict],
    is_great_spell: bool = False,
    exclude_full_id: str | None = None,
    exclude_project_id: str | None = None,
) -> dict:
    """Validate pattern geometry and compare against scanned patterns."""
    errors: list[str] = []
    warnings: list[str] = []
    conflicts: list[dict] = []

    try:
        norm_dir = validate_dir(start_dir)
    except ValueError as exc:
        return {
            "valid": False,
            "errors": [str(exc)],
            "warnings": [],
            "conflicts": [],
            "points": [],
        }

    try:
        norm_sig = validate_signature(sig)
    except ValueError as exc:
        return {
            "valid": False,
            "errors": [str(exc)],
            "warnings": [],
            "conflicts": [],
            "points": [],
        }

    pts = points_from(norm_dir, norm_sig)
    _, has_dup = undirected_edges(pts)
    if has_dup:
        errors.append("存在重复走过的边（游戏内法杖无法绘制同一条边两次）")
    if "s" in norm_sig:
        errors.append("包含 180° 折返 's'，游戏内无法直接绘制")

    target_shape = shape_key(norm_dir, norm_sig)
    target_shape_repr = repr(target_shape)

    for rec in existing:
        if exclude_full_id and rec["fullId"] == exclude_full_id:
            if not exclude_project_id or rec["projectId"] == exclude_project_id:
                continue
        if rec["signature"] == norm_sig:
            conflicts.append(
                {
                    **{k: v for k, v in rec.items() if k != "shapeTuple"},
                    "kind": "exact",
                    "severity": "error",
                    "reason": f"签名完全冲突：{rec['fullId']}（起始方向不计，Hex 按 signature 查表）",
                }
            )
        elif rec.get("shapeTuple", rec["shapeKey"]) == (
            target_shape if "shapeTuple" in rec else target_shape_repr
        ):
            sev = "error" if is_great_spell else "warning"
            reason = (
                f"形状冲突（卓越法术禁止同形）：{rec['fullId']}"
                if is_great_spell
                else f"同形异笔顺：{rec['fullId']}（旋转/起始方向不同）"
            )
            conflicts.append(
                {
                    **{k: v for k, v in rec.items() if k != "shapeTuple"},
                    "kind": "shape",
                    "severity": sev,
                    "reason": reason,
                }
            )

    for c in conflicts:
        if c["severity"] == "error":
            errors.append(c["reason"])
        else:
            warnings.append(c["reason"])

    return {
        "valid": len(errors) == 0,
        "startDir": norm_dir,
        "signature": norm_sig,
        "errors": errors,
        "warnings": warnings,
        "conflicts": conflicts,
        "points": [{"q": q, "r": r} for q, r in pts],
        "dirs": list(DIRS),
    }
