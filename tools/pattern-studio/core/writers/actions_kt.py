"""Writer for Kotlin `object XxxActions : ...` files using `val CONST = make(...)`."""

from __future__ import annotations

import re

from . import (
    detect_eol,
    find_matching_paren,
    insert_import_line,
    iter_code_spans,
    split_top_level_args,
    unquote_string_literal,
)


def apply_actions_kt(
    text: str,
    *,
    pattern_id: str,
    const_name: str,
    start_dir: str,
    signature: str,
    op_expr: str,
    op_import: str = "",
) -> str:
    eol = detect_eol(text)
    mask = iter_code_spans(text)

    # Duplicate check (only in real code, outside comments).
    for m in re.finditer(r'\bmake\s*\(\s*"([^"]+)"', text):
        if mask[m.start()] and m.group(1) == pattern_id:
            raise ValueError(f'动作 ID "{pattern_id}" 已存在于注册文件中')

    for m in re.finditer(r'\bval\s+([A-Za-z0-9_]+)\b', text):
        if mask[m.start()] and m.group(1) == const_name:
            raise ValueError(f'常量名 "{const_name}" 已存在于注册文件中')

    # Find last `val ... = make(` statement.
    val_make_re = re.compile(r'^([ \t]*)val\s+[A-Za-z0-9_]+(?:\s*:[^=]+)?\s*=\s*make\s*\(', re.M)
    last_match = None
    for m in val_make_re.finditer(text):
        if mask[m.start()]:
            last_match = m

    if last_match is not None:
        indent = last_match.group(1)
        open_paren = text.index("(", last_match.start())
        close_paren = find_matching_paren(text, open_paren)
        # Advance to end of that line (before EOL).
        line_end = text.find("\n", close_paren)
        if line_end == -1:
            insert_pos = len(text)
        else:
            insert_pos = line_end - 1 if line_end > 0 and text[line_end - 1] == "\r" else line_end
        new_stmt = f'{indent}val {const_name} = make("{pattern_id}", HexDir.{start_dir}, "{signature}", {op_expr})'
        updated = text[:insert_pos] + eol + new_stmt + text[insert_pos:]
    else:
        # Empty Actions object: insert before `private fun make(` or before closing `}`.
        anchor = re.search(r'^([ \t]*)(?:@Suppress[^\n]*\r?\n[ \t]*)?(?:private\s+)?fun\s+make\b', text, re.M)
        if anchor and mask[anchor.start()]:
            indent = anchor.group(1)
            new_stmt = f'{indent}val {const_name} = make("{pattern_id}", HexDir.{start_dir}, "{signature}", {op_expr}){eol}{eol}'
            updated = text[: anchor.start()] + new_stmt + text[anchor.start() :]
        else:
            close_idx = text.rfind("}")
            if close_idx == -1:
                raise ValueError("无法定位 Kotlin Actions 对象的插入位置")
            new_stmt = f'    val {const_name} = make("{pattern_id}", HexDir.{start_dir}, "{signature}", {op_expr}){eol}'
            updated = text[:close_idx] + new_stmt + text[close_idx:]

    if op_import.strip():
        updated = insert_import_line(updated, op_import, semicolon=False)
    return updated


def edit_actions_kt(
    text: str,
    *,
    original_id: str,
    pattern_id: str,
    const_name: str,
    start_dir: str,
    signature: str,
    op_expr: str,
    op_import: str = "",
) -> str:
    """Surgically update an existing `val CONST = make(...)` call in-place."""
    mask = iter_code_spans(text)
    val_make_re = re.compile(r'\bval\s+([A-Za-z0-9_]+)(?:\s*:[^=]+)?\s*=\s*make\s*\(')

    matches: list[tuple[re.Match[str], list[tuple[str, int, int]]]] = []
    other_ids: set[str] = set()
    other_consts: set[str] = set()

    for m in val_make_re.finditer(text):
        if not mask[m.start()]:
            continue
        open_p = text.index("(", m.start())
        close_p = find_matching_paren(text, open_p)
        args = split_top_level_args(text, open_p, close_p)
        if len(args) < 3:
            continue
        cur_id = unquote_string_literal(args[0][0])
        cur_const = m.group(1)
        if cur_id == original_id:
            after = text[close_p + 1 :].lstrip()
            if len(args) != 4 or after.startswith("{"):
                raise ValueError(f'"{original_id}" 使用了非标准 make(...) 写法，暂不支持自动修改')
            matches.append((m, args))
        else:
            if cur_id is not None:
                other_ids.add(cur_id)
            other_consts.add(cur_const)

    if not matches:
        raise ValueError(f'在注册文件中未找到动作 ID "{original_id}"')
    if len(matches) > 1:
        raise ValueError(f'在注册文件中找到多处 "{original_id}"，为避免误改已中止')

    if pattern_id != original_id and pattern_id in other_ids:
        raise ValueError(f'新动作 ID "{pattern_id}" 已存在于注册文件中')

    m, args = matches[0]
    orig_const = m.group(1)
    target_const = const_name.strip() or orig_const
    if target_const != orig_const and target_const in other_consts:
        raise ValueError(f'新常量名 "{target_const}" 已存在于注册文件中')

    replacements: list[tuple[int, int, str]] = [
        (m.start(1), m.end(1), target_const),
        (args[0][1], args[0][2], f'"{pattern_id}"'),
        (args[1][1], args[1][2], f"HexDir.{start_dir}"),
        (args[2][1], args[2][2], f'"{signature}"'),
        (args[3][1], args[3][2], op_expr),
    ]
    updated = text
    for s, e, rep in sorted(replacements, key=lambda x: x[0], reverse=True):
        updated = updated[:s] + rep + updated[e:]

    if op_import.strip():
        updated = insert_import_line(updated, op_import, semicolon=False)
    return updated
