"""Source-preserving writer for hexdoc `.flatten.json5` lang files."""

from __future__ import annotations

import json
import re

from . import detect_eol, find_matching_brace

BARE_KEY_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")


def _skip_ws_comments(text: str, i: int) -> int:
    n = len(text)
    while i < n:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            nl = text.find("\n", i)
            i = n if nl == -1 else nl + 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            i = n if end == -1 else end + 2
        else:
            break
    return i


def _read_string(text: str, i: int) -> tuple[str, int]:
    quote = text[i]
    i += 1
    n = len(text)
    chars: list[str] = []
    while i < n:
        ch = text[i]
        if ch == "\\" and i + 1 < n:
            nxt = text[i + 1]
            escapes = {"n": "\n", "r": "\r", "t": "\t", "\\": "\\", '"': '"', "'": "'"}
            if nxt in escapes:
                chars.append(escapes[nxt])
                i += 2
            elif nxt == "\n":
                i += 2
            elif nxt == "\r" and i + 2 < n and text[i + 2] == "\n":
                i += 3
            else:
                chars.append(nxt)
                i += 2
            continue
        if ch == quote:
            return "".join(chars), i + 1
        chars.append(ch)
        i += 1
    raise ValueError("JSON5 字符串未闭合")


def _skip_value(text: str, i: int) -> int:
    n = len(text)
    i = _skip_ws_comments(text, i)
    if i >= n:
        return i
    ch = text[i]
    if ch in ('"', "'"):
        _, nxt = _read_string(text, i)
        return nxt
    if ch == "{":
        return find_matching_brace(text, i) + 1
    if ch == "[":
        depth = 0
        while i < n:
            i = _skip_ws_comments(text, i)
            if i >= n:
                break
            c = text[i]
            if c in ('"', "'"):
                _, i = _read_string(text, i)
                continue
            if c == "[":
                depth += 1
            elif c == "]":
                depth -= 1
                if depth == 0:
                    return i + 1
            i += 1
        raise ValueError("JSON5 数组未闭合")

    while i < n:
        if text[i] in (",", "}", "\n"):
            break
        if text[i] == "/" and i + 1 < n and text[i + 1] in ("/", "*"):
            break
        i += 1
    return i


def _iter_object_entries(text: str, open_brace: int, close_brace: int):
    """Yield (key_str, key_start, val_start, val_end) for top-level entries inside { ... }."""
    i = open_brace + 1
    while i < close_brace:
        i = _skip_ws_comments(text, i)
        if i >= close_brace:
            break
        if text[i] == ",":
            i += 1
            continue
        key_start = i
        if text[i] in ('"', "'"):
            key_str, i = _read_string(text, i)
        else:
            m = re.match(r"[A-Za-z0-9_$\-]+", text[i:close_brace])
            if not m:
                break
            key_str = m.group(0)
            i += len(key_str)
        i = _skip_ws_comments(text, i)
        if i >= close_brace or text[i] != ":":
            break
        i += 1
        val_start = _skip_ws_comments(text, i)
        val_end = _skip_value(text, val_start)
        yield key_str, key_start, val_start, val_end
        i = val_end


def find_block_span(text: str, key_path: list[str]) -> tuple[int, int] | None:
    root_open = text.find("{")
    if root_open == -1:
        return None
    cur_open = root_open
    cur_close = find_matching_brace(text, cur_open)
    for part in key_path:
        found = None
        for k, _, vs, ve in _iter_object_entries(text, cur_open, cur_close):
            if k == part and vs < len(text) and text[vs] == "{":
                found = (vs, ve - 1)
                break
        if found is None:
            return None
        cur_open, cur_close = found
    return cur_open, cur_close


def _prev_significant_char(text: str, start_limit: int, end_idx: int) -> int | None:
    """Return index of last non-whitespace, non-comment character before end_idx."""
    # Scan forward from start_limit tracking last token end (handles // and /* */ safely).
    i = start_limit
    last_pos: int | None = None
    while i < end_idx:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif ch == "/" and i + 1 < end_idx and text[i + 1] == "/":
            nl = text.find("\n", i, end_idx)
            i = end_idx if nl == -1 else nl + 1
        elif ch == "/" and i + 1 < end_idx and text[i + 1] == "*":
            end = text.find("*/", i + 2, end_idx)
            i = end_idx if end == -1 else end + 2
        elif ch in ('"', "'"):
            _, nxt = _read_string(text, i)
            last_pos = min(nxt, end_idx) - 1
            i = nxt
        else:
            last_pos = i
            i += 1
    return last_pos


def _format_json5_key(key: str) -> str:
    if BARE_KEY_RE.match(key):
        return key
    return json.dumps(key, ensure_ascii=False)


def insert_into_flatten_block(text: str, key_path: list[str], leaf_key: str, value: str) -> str | None:
    span = find_block_span(text, key_path)
    if span is None:
        return None
    open_idx, close_idx = span
    entries = list(_iter_object_entries(text, open_idx, close_idx))
    for k, _, _, _ in entries:
        if k == leaf_key:
            raise ValueError(f'语言键 "{ ".".join(key_path + [leaf_key]) }" 已存在')

    eol = detect_eol(text)
    if entries:
        first_key_start = entries[0][1]
        line_start = text.rfind("\n", 0, first_key_start) + 1
        indent = re.match(r"[ \t]*", text[line_start:first_key_start]).group(0)
    else:
        close_line_start = text.rfind("\n", 0, close_idx) + 1
        parent_indent = re.match(r"[ \t]*", text[close_line_start:close_idx]).group(0)
        indent = parent_indent + "  "

    # Ensure previous entry ends with a comma if needed.
    prev_sig = _prev_significant_char(text, open_idx + 1, close_idx)
    updated = text
    shift = 0
    if prev_sig is not None and updated[prev_sig] != ",":
        updated = updated[: prev_sig + 1] + "," + updated[prev_sig + 1 :]
        shift = 1
    adj_close = close_idx + shift

    close_line_start = updated.rfind("\n", 0, adj_close) + 1
    fmt_key = _format_json5_key(leaf_key)
    fmt_val = json.dumps(value, ensure_ascii=False)
    new_line = f"{indent}{fmt_key}: {fmt_val},{eol}"

    return updated[:close_line_start] + new_line + updated[close_line_start:]


def _parse_object_tree(text: str, open_brace: int, close_brace: int) -> dict:
    tree: dict = {}
    for k, _, vs, ve in _iter_object_entries(text, open_brace, close_brace):
        if vs < len(text) and text[vs] == "{":
            tree[k] = _parse_object_tree(text, vs, ve - 1)
        elif vs < len(text) and text[vs] in ('"', "'"):
            val, _ = _read_string(text, vs)
            tree[k] = val
    return tree


def parse_flatten_tree(text: str) -> dict:
    """Parse nested string/object entries of a .flatten.json5 file into a nested dict."""
    root_open = text.find("{")
    if root_open == -1:
        return {}
    root_close = find_matching_brace(text, root_open)
    return _parse_object_tree(text, root_open, root_close)


def get_flatten_value(tree: dict, key_path: list[str], leaf_key: str) -> str | None:
    cur: object = tree
    for part in key_path:
        if not isinstance(cur, dict) or part not in cur:
            return None
        cur = cur[part]
    if isinstance(cur, dict):
        val = cur.get(leaf_key)
        return val if isinstance(val, str) else None
    return None


def upsert_into_flatten_block(text: str, key_path: list[str], leaf_key: str, value: str) -> str | None:
    span = find_block_span(text, key_path)
    if span is None:
        return None
    open_idx, close_idx = span
    for k, _, vs, _ in _iter_object_entries(text, open_idx, close_idx):
        if k == leaf_key:
            if vs < len(text) and text[vs] in ('"', "'"):
                old_val, val_end = _read_string(text, vs)
                if old_val == value:
                    return text
                return text[:vs] + json.dumps(value, ensure_ascii=False) + text[val_end:]
            raise ValueError(f'语言键 "{ ".".join(key_path + [leaf_key]) }" 不是字符串，无法覆盖')
    return insert_into_flatten_block(text, key_path, leaf_key, value)


def apply_lang_flatten(
    text: str,
    *,
    modid: str,
    pattern_id: str,
    action_name: str,
    page_key: str | None = None,
    page_text: str = "",
    upsert: bool = False,
) -> tuple[str, list[str]]:
    """Return (updated_text, missing_snippets) for flatten.json5."""
    updated = text
    snippets: list[str] = []
    fn = upsert_into_flatten_block if upsert else insert_into_flatten_block

    if action_name.strip():
        res = fn(
            updated,
            ["hexcasting", "action", f"{modid}:"],
            pattern_id,
            action_name,
        )
        if res is None:
            snippets.append(
                f'// 未找到 hexcasting.action."{modid}:" 块，请手动添加：\n'
                f'{_format_json5_key(pattern_id)}: {json.dumps(action_name, ensure_ascii=False)},'
            )
        else:
            updated = res

    if page_key and page_text.strip():
        parts = page_key.split(".")
        if page_key.endswith("." + pattern_id):
            prefix_parts = page_key[: -(len(pattern_id) + 1)].split(".")
            leaf = pattern_id
        else:
            prefix_parts = parts[:-1]
            leaf = parts[-1]
        res = fn(updated, prefix_parts, leaf, page_text)
        if res is None:
            snippets.append(
                f'// 未找到 {".".join(prefix_parts)} 块，请手动添加：\n'
                f'{_format_json5_key(leaf)}: {json.dumps(page_text, ensure_ascii=False)},'
            )
        else:
            updated = res

    return updated, snippets
