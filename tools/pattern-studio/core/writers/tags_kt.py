"""Writer for Kotlin `*ActionTags.kt` files (per-world great spells)."""

from __future__ import annotations

import re

from . import detect_eol, find_matching_paren, insert_import_line, iter_code_spans


def apply_tags_kt(
    text: str,
    *,
    actions_class: str,
    actions_package: str | None,
    const_name: str,
) -> str:
    eol = detect_eol(text)
    mask = iter_code_spans(text)

    entry_ref = f"{actions_class}.{const_name}"
    if re.search(rf'\b{re.escape(actions_class)}\s*\.\s*{re.escape(const_name)}\b', text):
        # Verify whether occurrence is in real code
        for m in re.finditer(rf'\b{re.escape(actions_class)}\s*\.\s*{re.escape(const_name)}\b', text):
            if mask[m.start()]:
                raise ValueError(f"标签文件中已包含 {entry_ref}")

    arr_re = re.compile(r'\barrayOf\s*(?:<(?:[^<>]|<[^<>]*>)*>)?\s*\(')
    arr_match = None
    for m in arr_re.finditer(text):
        if mask[m.start()]:
            arr_match = m
            break
    if arr_match is None:
        raise ValueError("未找到活动的 arrayOf(...) 调用")

    open_paren = text.index("(", arr_match.start())
    close_paren = find_matching_paren(text, open_paren)
    inner = text[open_paren + 1 : close_paren]

    line_start = text.rfind("\n", 0, arr_match.start()) + 1
    base_indent = re.match(r"[ \t]*", text[line_start : arr_match.start()]).group(0)
    elem_indent = base_indent + "    "

    if not inner.strip():
        # Empty arrayOf() or arrayOf<...>()
        new_inner = f"{eol}{elem_indent}{entry_ref},{eol}{base_indent}"
        updated = text[: open_paren + 1] + new_inner + text[close_paren:]
    else:
        # Non-empty arrayOf(...)
        if "\n" in inner:
            # Find last non-ws char inside inner
            stripped_inner = inner.rstrip()
            last_elem_end = open_paren + 1 + len(stripped_inner)
            # Detect indentation from existing element line
            first_nl = inner.find("\n")
            after_nl = inner[first_nl + 1 :]
            m_ind = re.match(r"[ \t]*", after_nl)
            if m_ind and m_ind.group(0):
                elem_indent = m_ind.group(0)
            updated = text
            if not stripped_inner.endswith(","):
                updated = updated[:last_elem_end] + "," + updated[last_elem_end:]
                last_elem_end += 1
            updated = updated[:last_elem_end] + f"{eol}{elem_indent}{entry_ref}," + updated[last_elem_end:]
        else:
            # Single-line arrayOf(A, B)
            stripped_inner = inner.strip().rstrip(",")
            new_inner = f"{stripped_inner}, {entry_ref}"
            updated = text[: open_paren + 1] + new_inner + text[close_paren:]

    if actions_package:
        updated = insert_import_line(updated, f"{actions_package}.{actions_class}", semicolon=False)
    return updated


def remove_tags_kt(
    text: str,
    *,
    actions_class: str,
    const_name: str,
) -> str:
    """Remove `Actions.CONST_NAME` from active arrayOf(...) in ActionTags.kt if present."""
    mask = iter_code_spans(text)
    eol = detect_eol(text)
    ref_re = re.compile(rf'\b{re.escape(actions_class)}\s*\.\s*{re.escape(const_name)}\b')

    arr_re = re.compile(r'\barrayOf\s*(?:<(?:[^<>]|<[^<>]*>)*>)?\s*\(')
    arr_match = None
    for m in arr_re.finditer(text):
        if mask[m.start()]:
            arr_match = m
            break
    if arr_match is None:
        return text

    open_paren = text.index("(", arr_match.start())
    close_paren = find_matching_paren(text, open_paren)
    inner = text[open_paren + 1 : close_paren]
    hit = ref_re.search(inner)
    if not hit or not mask[open_paren + 1 + hit.start()]:
        return text

    # Line-based removal if entry sits on its own line inside arrayOf(...)
    abs_start = open_paren + 1 + hit.start()
    line_start = text.rfind("\n", open_paren, abs_start)
    line_end = text.find("\n", abs_start, close_paren)
    if line_start != -1 and line_end != -1:
        line_body = text[line_start + 1 : line_end].strip().rstrip(",")
        if ref_re.fullmatch(line_body):
            return text[: line_start + 1] + text[line_end + 1 :]

    # Inline fallback: split elements cleanly
    items = [p.strip() for p in inner.split(",") if p.strip()]
    kept = [p for p in items if not ref_re.fullmatch(p)]
    new_inner = ", ".join(kept)
    if "\n" in inner and kept:
        new_inner = eol + eol.join(f"            {p}," for p in kept) + eol + "        "
    return text[: open_paren + 1] + new_inner + text[close_paren:]
