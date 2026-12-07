"""Shared helpers for source-preserving file writers."""

from __future__ import annotations

import difflib
import re


def detect_eol(text: str) -> str:
    return "\r\n" if "\r\n" in text else "\n"


def make_const_name(pattern_id: str) -> str:
    """Convert an action id like 'self/memory_read' into 'SELF_MEMORY_READ'."""
    cleaned = re.sub(r"[^A-Za-z0-9]+", "_", pattern_id.strip()).strip("_").upper()
    if not cleaned:
        return "NEW_PATTERN"
    if cleaned[0].isdigit():
        cleaned = "OP_" + cleaned
    return cleaned


def make_unified_diff(rel_path: str, before: str, after: str) -> str:
    lines = difflib.unified_diff(
        before.splitlines(keepends=True),
        after.splitlines(keepends=True),
        fromfile=f"a/{rel_path}",
        tofile=f"b/{rel_path}",
    )
    return "".join(lines)


def insert_import_line(text: str, import_stmt: str, semicolon: bool = False) -> str:
    """Insert an import line alphabetically into the existing import block if absent."""
    stmt = import_stmt.strip()
    if not stmt:
        return text
    if stmt.startswith("import "):
        stmt = stmt[len("import "):].strip()
    stmt = stmt.rstrip(";").strip()
    if not stmt:
        return text

    full_line = f"import {stmt};" if semicolon else f"import {stmt}"
    eol = detect_eol(text)
    lines = text.split(eol)

    # Already imported?
    for line in lines:
        s = line.strip().rstrip(";")
        if s == f"import {stmt}":
            return text

    import_indices = [i for i, l in enumerate(lines) if l.lstrip().startswith("import ")]
    if import_indices:
        # Insert in sorted order within the existing import block, or after last import.
        insert_idx = import_indices[-1] + 1
        for idx in import_indices:
            existing = lines[idx].strip().rstrip(";")
            if existing > f"import {stmt}":
                insert_idx = idx
                break
        lines.insert(insert_idx, full_line)
        return eol.join(lines)

    # Fallback: right after package line.
    for idx, line in enumerate(lines):
        if line.lstrip().startswith("package "):
            lines.insert(idx + 1, "")
            lines.insert(idx + 2, full_line)
            return eol.join(lines)

    return full_line + eol + text


def find_matching_paren(text: str, open_idx: int) -> int:
    """Given index of '(', return index of matching ')', ignoring strings and comments."""
    n = len(text)
    depth = 0
    i = open_idx
    while i < n:
        ch = text[i]
        if ch in ('"', "'"):
            q = ch
            i += 1
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    i += 2
                    continue
                if text[i] == q:
                    i += 1
                    break
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            nl = text.find("\n", i)
            i = n if nl == -1 else nl + 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            i = n if end == -1 else end + 2
            continue
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ValueError("括号未闭合")


def find_matching_brace(text: str, open_idx: int) -> int:
    """Given index of '{', return index of matching '}', ignoring strings and comments."""
    n = len(text)
    depth = 0
    i = open_idx
    while i < n:
        ch = text[i]
        if ch in ('"', "'"):
            q = ch
            i += 1
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    i += 2
                    continue
                if text[i] == q:
                    i += 1
                    break
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            nl = text.find("\n", i)
            i = n if nl == -1 else nl + 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            end = text.find("*/", i + 2)
            i = n if end == -1 else end + 2
            continue
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ValueError("大括号未闭合")


def iter_code_spans(text: str):
    """Yield non-comment, non-string (start, end) slices or helper index mask."""
    n = len(text)
    mask = bytearray(b"\x01" * n)
    i = 0
    while i < n:
        ch = text[i]
        if ch in ('"', "'"):
            q = ch
            mask[i] = 0
            i += 1
            while i < n:
                mask[i] = 0
                if text[i] == "\\" and i + 1 < n:
                    mask[i + 1] = 0
                    i += 2
                    continue
                if text[i] == q:
                    i += 1
                    break
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "/":
            while i < n and text[i] != "\n":
                mask[i] = 0
                i += 1
            continue
        if ch == "/" and i + 1 < n and text[i + 1] == "*":
            mask[i] = 0
            mask[i + 1] = 0
            i += 2
            while i < n:
                mask[i] = 0
                if i + 1 < n and text[i] == "*" and text[i + 1] == "/":
                    mask[i + 1] = 0
                    i += 2
                    break
                i += 1
            continue
        i += 1
    return mask


def split_top_level_args(text: str, open_paren_idx: int, close_paren_idx: int) -> list[tuple[str, int, int]]:
    """Split top-level comma-separated args between '(' and ')' returning (arg_text, start, end)."""
    args: list[tuple[str, int, int]] = []
    i = open_paren_idx + 1
    cur_start = i
    paren = 0
    bracket = 0
    brace = 0
    angle = 0

    def push_arg(raw_end: int) -> None:
        seg = text[cur_start:raw_end]
        l_strip = len(seg) - len(seg.lstrip())
        r_strip = len(seg) - len(seg.rstrip())
        s = cur_start + l_strip
        e = raw_end - r_strip
        if s < e:
            args.append((text[s:e], s, e))
        else:
            args.append(("", cur_start, raw_end))

    while i < close_paren_idx:
        ch = text[i]
        if ch in ('"', "'"):
            q = ch
            i += 1
            while i < close_paren_idx:
                if text[i] == "\\" and i + 1 < close_paren_idx:
                    i += 2
                    continue
                if text[i] == q:
                    i += 1
                    break
                i += 1
            continue
        if ch == "/" and i + 1 < close_paren_idx and text[i + 1] == "/":
            nl = text.find("\n", i, close_paren_idx)
            i = close_paren_idx if nl == -1 else nl + 1
            continue
        if ch == "/" and i + 1 < close_paren_idx and text[i + 1] == "*":
            end = text.find("*/", i + 2, close_paren_idx)
            i = close_paren_idx if end == -1 else end + 2
            continue

        if ch == "(":
            paren += 1
        elif ch == ")" and paren > 0:
            paren -= 1
        elif ch == "[":
            bracket += 1
        elif ch == "]" and bracket > 0:
            bracket -= 1
        elif ch == "{":
            brace += 1
        elif ch == "}" and brace > 0:
            brace -= 1
        elif ch == "<":
            angle += 1
        elif ch == ">" and angle > 0:
            angle -= 1
        elif ch == "," and paren == 0 and bracket == 0 and brace == 0 and angle == 0:
            push_arg(i)
            cur_start = i + 1
        i += 1

    if cur_start < close_paren_idx and text[cur_start:close_paren_idx].strip():
        push_arg(close_paren_idx)
    return args


def unquote_string_literal(expr: str) -> str | None:
    s = expr.strip()
    if len(s) >= 2 and s[0] == '"' and s[-1] == '"':
        inner = s[1:-1]
        # Avoid interpreting complex escapes wrong; simple unescape for action ids/sigs
        return inner.replace('\\"', '"').replace("\\\\", "\\")
    return None

