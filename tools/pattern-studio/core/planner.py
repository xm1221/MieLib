"""Orchestrate preview diffs and safe file writes across an addon repository."""

from __future__ import annotations

import hashlib
from pathlib import Path

from .profiles import RepoProfile, extract_tagged_consts
from .scanner import check_pattern, scan_all
from .writers import make_const_name, make_unified_diff
from .writers.actions_java import apply_actions_java, edit_actions_java
from .writers.actions_kt import apply_actions_kt, edit_actions_kt
from .writers.lang_flatten import apply_lang_flatten
from .writers.lang_json import apply_lang_json
from .writers.tags_kt import apply_tags_kt, remove_tags_kt


def _sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _resolve_repo_file(profile: RepoProfile, rel_path: str) -> Path:
    root = Path(profile.root).resolve()
    target = (root / rel_path).resolve()
    try:
        target.relative_to(root)
    except ValueError as exc:
        raise ValueError(f"非法路径越界：{rel_path}") from exc
    return target


def _render_page_key(template: str | None, modid: str, pattern_id: str) -> str | None:
    if not template or not template.strip():
        return None
    return template.strip().replace("{modid}", modid).replace("{id}", pattern_id)


def build_plan(profile: RepoProfile, all_profiles: list[RepoProfile], payload: dict) -> dict:
    if not profile.exists:
        raise ValueError(f"目标仓库不存在：{profile.root}")
    if not profile.actions_file or not profile.actions_style:
        raise ValueError(f"仓库 {profile.name} 未探测到可写入的动作注册文件")

    mode = str(payload.get("mode", "create")).strip().lower()
    if mode not in ("create", "edit"):
        raise ValueError(f"未知操作模式：{mode}")

    pattern_id = str(payload.get("id", "")).strip()
    if not pattern_id:
        raise ValueError("动作 ID 不能为空")
    if " " in pattern_id or ":" in pattern_id:
        raise ValueError("动作 ID 不应包含空格或冒号（modid 会自动拼接）")

    original_id = str(payload.get("originalId") or pattern_id).strip()
    const_name = str(payload.get("constName") or "").strip() or make_const_name(pattern_id)
    start_dir = str(payload.get("startDir", "")).strip().upper()
    signature = str(payload.get("signature", "")).strip().lower()
    op_expr = str(payload.get("opExpr", "")).strip()
    if not op_expr:
        raise ValueError("Op 表达式不能为空（例如 OpFoo() 或 OpFoo）")
    op_import = str(payload.get("opImport", "")).strip()
    is_great_spell = bool(payload.get("isGreatSpell", False))
    allow_conflicts = bool(payload.get("allowConflicts", False))

    modid = profile.modid or profile.id
    existing = scan_all(all_profiles)
    check = check_pattern(
        start_dir,
        signature,
        existing,
        is_great_spell=is_great_spell,
        exclude_full_id=f"{modid}:{original_id}" if mode == "edit" else None,
        exclude_project_id=profile.id if mode == "edit" else None,
    )
    if check["errors"] and not allow_conflicts:
        raise ValueError("存在阻塞冲突或非法图形：\n" + "\n".join(check["errors"]))

    page_tpl = payload.get("pageKeyTemplate")
    if page_tpl is None:
        page_tpl = profile.page_key_template
    page_key = _render_page_key(page_tpl, modid, pattern_id)

    changes: list[dict] = []
    snippets: list[dict] = []

    # 1. Actions registry file
    act_rel = profile.actions_file
    act_path = _resolve_repo_file(profile, act_rel)
    act_before = act_path.read_text(encoding="utf-8-sig")
    if mode == "edit":
        if profile.actions_style == "kt-make":
            act_after = edit_actions_kt(
                act_before,
                original_id=original_id,
                pattern_id=pattern_id,
                const_name=const_name,
                start_dir=check["startDir"],
                signature=check["signature"],
                op_expr=op_expr,
                op_import=op_import,
            )
        else:
            act_after = edit_actions_java(
                act_before,
                style=profile.actions_style,
                original_id=original_id,
                pattern_id=pattern_id,
                start_dir=check["startDir"],
                signature=check["signature"],
                op_expr=op_expr,
                op_import=op_import,
            )
    else:
        if profile.actions_style == "kt-make":
            act_after = apply_actions_kt(
                act_before,
                pattern_id=pattern_id,
                const_name=const_name,
                start_dir=check["startDir"],
                signature=check["signature"],
                op_expr=op_expr,
                op_import=op_import,
            )
        else:
            act_after = apply_actions_java(
                act_before,
                style=profile.actions_style,
                pattern_id=pattern_id,
                start_dir=check["startDir"],
                signature=check["signature"],
                op_expr=op_expr,
                op_import=op_import,
            )

    if act_after != act_before:
        changes.append(
            {
                "relPath": act_rel,
                "role": "actions",
                "beforeHash": _sha256(act_before),
                "before": act_before,
                "after": act_after,
                "diff": make_unified_diff(act_rel, act_before, act_after),
            }
        )

    # 2. Lang files (upsert in edit mode, insert in create mode)
    lang_inputs: dict = payload.get("langs") or {}
    action_key = f"hexcasting.action.{modid}:{pattern_id}"
    upsert = mode == "edit"
    for lang_code, lang_rel in profile.langs.items():
        entry = lang_inputs.get(lang_code) or {}
        name_val = str(entry.get("name", ""))
        page_val = str(entry.get("page", ""))
        if not name_val.strip() and not page_val.strip():
            continue

        # In edit mode, preserve existing specific pageKey if supplied by UI
        effective_page_key = str(entry.get("pageKey") or "").strip() or page_key
        lang_path = _resolve_repo_file(profile, lang_rel)
        lang_before = lang_path.read_text(encoding="utf-8-sig")

        if profile.lang_format == "json":
            prefixes = ()
            if page_tpl and "{id}" in page_tpl:
                prefixes = (page_tpl.replace("{modid}", modid).split("{id}")[0],)
            lang_after = apply_lang_json(
                lang_before,
                action_key=action_key,
                action_name=name_val,
                page_key=effective_page_key,
                page_text=page_val,
                modid=modid,
                page_prefixes=prefixes,
                upsert=upsert,
            )
        elif profile.lang_format == "flatten.json5":
            lang_after, lang_snips = apply_lang_flatten(
                lang_before,
                modid=modid,
                pattern_id=pattern_id,
                action_name=name_val,
                page_key=effective_page_key,
                page_text=page_val,
                upsert=upsert,
            )
            for s in lang_snips:
                snippets.append({"title": f"{lang_rel} 手动片段", "code": s})
        else:
            continue

        if lang_after != lang_before:
            changes.append(
                {
                    "relPath": lang_rel,
                    "role": f"lang:{lang_code}",
                    "beforeHash": _sha256(lang_before),
                    "before": lang_before,
                    "after": lang_after,
                    "diff": make_unified_diff(lang_rel, lang_before, lang_after),
                }
            )

    # 3. Great spell ActionTags
    ref = f"{profile.actions_class or 'Actions'}.{const_name}"
    tagged_consts = extract_tagged_consts(profile)
    was_tagged = const_name in tagged_consts

    if is_great_spell and not was_tagged:
        if profile.tags_writable and profile.tags_file:
            tag_rel = profile.tags_file
            tag_path = _resolve_repo_file(profile, tag_rel)
            tag_before = tag_path.read_text(encoding="utf-8-sig")
            try:
                tag_after = apply_tags_kt(
                    tag_before,
                    actions_class=profile.actions_class or "Actions",
                    actions_package=profile.actions_package,
                    const_name=const_name,
                )
                if tag_after != tag_before:
                    changes.append(
                        {
                            "relPath": tag_rel,
                            "role": "tags",
                            "beforeHash": _sha256(tag_before),
                            "before": tag_before,
                            "after": tag_after,
                            "diff": make_unified_diff(tag_rel, tag_before, tag_after),
                        }
                    )
            except ValueError as exc:
                snippets.append(
                    {
                        "title": f"{tag_rel}（无法安全写入：{exc}）",
                        "code": (
                            f"for (entry in arrayOf(\n"
                            f"    {ref},\n"
                            f")) {{\n"
                            f"    tag(HexTags.Actions.CAN_START_ENLIGHTEN).add(entry.key)\n"
                            f"    tag(HexTags.Actions.PER_WORLD_PATTERN).add(entry.key)\n"
                            f"    tag(HexTags.Actions.REQUIRES_ENLIGHTENMENT).add(entry.key)\n"
                            f"}}"
                        ),
                    }
                )
        else:
            snippets.append(
                {
                    "title": f"卓越法术标签片段（{profile.tags_reason}）",
                    "code": (
                        f"// 加入 {profile.tags_file or 'ActionTags.kt'} 的 arrayOf(...) 中：\n"
                        f"for (entry in arrayOf(\n"
                        f"    {ref},\n"
                        f")) {{\n"
                        f"    tag(HexTags.Actions.CAN_START_ENLIGHTEN).add(entry.key)\n"
                        f"    tag(HexTags.Actions.PER_WORLD_PATTERN).add(entry.key)\n"
                        f"    tag(HexTags.Actions.REQUIRES_ENLIGHTENMENT).add(entry.key)\n"
                        f"}}"
                    ),
                }
            )
    elif mode == "edit" and not is_great_spell and was_tagged:
        if profile.tags_writable and profile.tags_file:
            tag_rel = profile.tags_file
            tag_path = _resolve_repo_file(profile, tag_rel)
            tag_before = tag_path.read_text(encoding="utf-8-sig")
            tag_after = remove_tags_kt(
                tag_before,
                actions_class=profile.actions_class or "Actions",
                const_name=const_name,
            )
            if tag_after != tag_before:
                changes.append(
                    {
                        "relPath": tag_rel,
                        "role": "tags",
                        "beforeHash": _sha256(tag_before),
                        "before": tag_before,
                        "after": tag_after,
                        "diff": make_unified_diff(tag_rel, tag_before, tag_after),
                    }
                )

    return {
        "mode": mode,
        "projectId": profile.id,
        "fullId": f"{modid}:{pattern_id}",
        "constName": const_name,
        "check": check,
        "changes": changes,
        "snippets": snippets,
    }


def apply_plan(
    profile: RepoProfile,
    all_profiles: list[RepoProfile],
    payload: dict,
    expected_hashes: dict[str, str] | None = None,
) -> dict:
    plan = build_plan(profile, all_profiles, payload)
    expected_hashes = expected_hashes or {}

    allowed_files: set[str] = set()
    if profile.actions_file:
        allowed_files.add(profile.actions_file)
    allowed_files.update(profile.langs.values())
    if profile.tags_file:
        allowed_files.add(profile.tags_file)

    targets: list[tuple[Path, str, str]] = []
    for ch in plan["changes"]:
        rel = ch["relPath"]
        if rel not in allowed_files:
            raise ValueError(f"拒绝写入未授权文件：{rel}")
        target = _resolve_repo_file(profile, rel)
        current = target.read_text(encoding="utf-8-sig")
        cur_hash = _sha256(current)
        if cur_hash != ch["beforeHash"]:
            raise ValueError(f"文件在预览后被修改：{rel}")
        if rel in expected_hashes and expected_hashes[rel] != cur_hash:
            raise ValueError(f"文件 {rel} 已被外部修改，请重新预览")
        targets.append((target, ch["after"], rel))

    written: list[str] = []
    for target, new_content, rel in targets:
        raw_bytes = target.read_bytes()
        encoding = "utf-8-sig" if raw_bytes.startswith(b"\xef\xbb\xbf") else "utf-8"
        with open(target, "w", encoding=encoding, newline="") as fh:
            fh.write(new_content)
        written.append(rel)

    return {
        "ok": True,
        "mode": plan["mode"],
        "written": written,
        "snippets": plan["snippets"],
        "fullId": plan["fullId"],
    }
