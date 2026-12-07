"""Source-preserving writer for flat Minecraft `.json` lang files."""

from __future__ import annotations

import json
import re

from . import detect_eol

LINE_KV_RE = re.compile(r'^([ \t]*)"((?:[^"\\]|\\.)*)"\s*:')


def _insert_one(text: str, key: str, value: str, anchor_prefixes: tuple[str, ...]) -> str:
    data = json.loads(text)
    if key in data:
        raise ValueError(f'语言键 "{key}" 已存在于语言文件中')

    eol = detect_eol(text)
    has_trailing_nl = text.endswith("\n")
    lines = text.splitlines()

    anchor_idx = -1
    last_kv_idx = -1
    close_brace_idx = -1

    for idx, line in enumerate(lines):
        stripped = line.strip()
        if stripped == "}":
            close_brace_idx = idx
        m = LINE_KV_RE.match(line)
        if m:
            last_kv_idx = idx
            k_raw = json.loads(f'"{m.group(2)}"')
            if any(k_raw.startswith(p) for p in anchor_prefixes):
                anchor_idx = idx

    encoded_key = json.dumps(key, ensure_ascii=False)
    encoded_val = json.dumps(value, ensure_ascii=False)

    if anchor_idx != -1:
        indent = LINE_KV_RE.match(lines[anchor_idx]).group(1)
        target_line = lines[anchor_idx].rstrip()
        if target_line.endswith(","):
            new_line = f"{indent}{encoded_key}: {encoded_val},"
            lines.insert(anchor_idx + 1, new_line)
        else:
            # Anchor was the final property before `}`.
            lines[anchor_idx] = target_line + ","
            new_line = f"{indent}{encoded_key}: {encoded_val}"
            lines.insert(anchor_idx + 1, new_line)
    elif last_kv_idx != -1:
        indent = LINE_KV_RE.match(lines[last_kv_idx]).group(1)
        target_line = lines[last_kv_idx].rstrip()
        if not target_line.endswith(","):
            lines[last_kv_idx] = target_line + ","
        new_line = f"{indent}{encoded_key}: {encoded_val}"
        lines.insert(last_kv_idx + 1, new_line)
    elif close_brace_idx != -1:
        lines.insert(close_brace_idx, f"  {encoded_key}: {encoded_val}")
    else:
        raise ValueError("无法识别 JSON 语言文件结构")

    out = eol.join(lines) + (eol if has_trailing_nl else "")
    # Guarantee resulting file is strictly valid JSON.
    json.loads(out)
    return out


def _upsert_one(text: str, key: str, value: str, anchor_prefixes: tuple[str, ...]) -> str:
    data = json.loads(text)
    if key not in data:
        return _insert_one(text, key, value, anchor_prefixes)
    if data[key] == value:
        return text

    eol = detect_eol(text)
    has_trailing_nl = text.endswith("\n")
    lines = text.splitlines()
    for idx, line in enumerate(lines):
        m = LINE_KV_RE.match(line)
        if not m:
            continue
        k_raw = json.loads(f'"{m.group(2)}"')
        if k_raw != key:
            continue
        # Locate string value after ':'
        pos = m.end()
        while pos < len(line) and line[pos].isspace():
            pos += 1
        if pos >= len(line) or line[pos] != '"':
            raise ValueError(f'语言键 "{key}" 的值不是单行字符串，无法自动替换')
        end = pos + 1
        while end < len(line):
            if line[end] == "\\" and end + 1 < len(line):
                end += 2
                continue
            if line[end] == '"':
                break
            end += 1
        if end >= len(line):
            raise ValueError(f'语言键 "{key}" 跨行或未闭合，无法自动替换')
        lines[idx] = line[:pos] + json.dumps(value, ensure_ascii=False) + line[end + 1 :]
        out = eol.join(lines) + (eol if has_trailing_nl else "")
        json.loads(out)
        return out

    raise ValueError(f'未能在文件中定位语言键 "{key}"')


def apply_lang_json(
    text: str,
    *,
    action_key: str,
    action_name: str,
    page_key: str | None = None,
    page_text: str = "",
    modid: str = "",
    page_prefixes: tuple[str, ...] = (),
    upsert: bool = False,
) -> str:
    updated = text
    fn = _upsert_one if upsert else _insert_one
    if action_name.strip():
        updated = fn(
            updated,
            action_key,
            action_name,
            (f"hexcasting.action.{modid}:", "hexcasting.action."),
        )
    if page_key and page_text.strip():
        prefixes = page_prefixes or (
            f"{modid}.page.",
            f"{modid}.advice.",
            "hexcasting.page.",
        )
        updated = fn(updated, page_key, page_text, prefixes)
    return updated
