"""Writer for Java action registry files (`java-helper` and `java-register`)."""

from __future__ import annotations

import re

from . import (
    detect_eol,
    find_matching_brace,
    find_matching_paren,
    insert_import_line,
    iter_code_spans,
    split_top_level_args,
    unquote_string_literal,
)


def apply_actions_java(
    text: str,
    *,
    style: str,
    pattern_id: str,
    start_dir: str,
    signature: str,
    op_expr: str,
    op_import: str = "",
) -> str:
    eol = detect_eol(text)
    mask = iter_code_spans(text)

    if style == "java-helper":
        dup_re = re.compile(r'ActionRegistryHelper\.register\s*\(\s*\w+\s*,\s*"([^"]+)"')
        call_re = re.compile(r'^([ \t]*)ActionRegistryHelper\.register\s*\(', re.M)
        build_line = (
            lambda indent, reg_arg: f'{indent}ActionRegistryHelper.register({reg_arg}, "{pattern_id}", "{signature}", HexDir.{start_dir}, {op_expr});'
        )
    elif style == "java-register":
        dup_re = re.compile(r'(?<![.\w])register\s*\(\s*"([^"]+)"')
        call_re = re.compile(r'^([ \t]*)register\s*\(', re.M)
        build_line = (
            lambda indent, _reg_arg: f'{indent}register("{pattern_id}", "{signature}", HexDir.{start_dir}, {op_expr});'
        )
    else:
        raise ValueError(f"不支持的 Java 注册风格: {style}")

    for m in dup_re.finditer(text):
        if mask[m.start()] and m.group(1) == pattern_id:
            raise ValueError(f'动作 ID "{pattern_id}" 已存在于注册文件中')

    reg_arg = "registerer"
    last_call = None
    for m in call_re.finditer(text):
        if mask[m.start()]:
            last_call = m
            if style == "java-helper":
                arg_m = re.match(r'\(\s*([A-Za-z0-9_]+)\s*,', text[m.end() - 1 :])
                if arg_m:
                    reg_arg = arg_m.group(1)

    if last_call is not None:
        indent = last_call.group(1)
        open_paren = text.index("(", last_call.start())
        close_paren = find_matching_paren(text, open_paren)
        semi = text.find(";", close_paren)
        anchor = semi + 1 if semi != -1 and semi - close_paren < 8 else close_paren + 1
        line_end = text.find("\n", anchor)
        if line_end == -1:
            insert_pos = len(text)
        else:
            insert_pos = line_end - 1 if line_end > 0 and text[line_end - 1] == "\r" else line_end
        new_stmt = build_line(indent, reg_arg)
        updated = text[:insert_pos] + eol + new_stmt + text[insert_pos:]
    else:
        # Empty init() method fallback (e.g. AlmightlyStaffActions.java).
        init_m = re.search(r'^([ \t]*)public\s+static\s+void\s+init\s*\([^)]*\)\s*\{', text, re.M)
        if not init_m:
            raise ValueError("无法定位 Java init() 方法的插入位置")
        method_indent = init_m.group(1)
        body_indent = method_indent + "    "
        open_brace = init_m.end() - 1
        close_brace = find_matching_brace(text, open_brace)
        line_start = text.rfind("\n", 0, close_brace)
        insert_pos = close_brace if line_start == -1 else line_start + 1
        new_stmt = build_line(body_indent, reg_arg) + eol
        updated = text[:insert_pos] + new_stmt + text[insert_pos:]

    if op_import.strip():
        updated = insert_import_line(updated, op_import, semicolon=True)
    return updated


def edit_actions_java(
    text: str,
    *,
    style: str,
    original_id: str,
    pattern_id: str,
    start_dir: str,
    signature: str,
    op_expr: str,
    op_import: str = "",
) -> str:
    """Surgically update an existing Java registration call in-place."""
    mask = iter_code_spans(text)
    if style == "java-helper":
        call_re = re.compile(r'ActionRegistryHelper\.register\s*\(')
        id_idx, sig_idx, dir_idx, op_idx, expected_argc = 1, 2, 3, 4, 5
    elif style == "java-register":
        call_re = re.compile(r'(?<![.\w])register\s*\(')
        id_idx, sig_idx, dir_idx, op_idx, expected_argc = 0, 1, 2, 3, 4
    else:
        raise ValueError(f"不支持的 Java 注册风格: {style}")

    matches: list[list[tuple[str, int, int]]] = []
    other_ids: set[str] = set()
    for m in call_re.finditer(text):
        if not mask[m.start()]:
            continue
        open_p = text.index("(", m.start())
        close_p = find_matching_paren(text, open_p)
        args = split_top_level_args(text, open_p, close_p)
        if len(args) != expected_argc:
            continue
        cur_id = unquote_string_literal(args[id_idx][0])
        if cur_id == original_id:
            matches.append(args)
        elif cur_id is not None:
            other_ids.add(cur_id)

    if not matches:
        raise ValueError(f'在注册文件中未找到动作 ID "{original_id}"')
    if len(matches) > 1:
        raise ValueError(f'在注册文件中找到多处 "{original_id}"，为避免误改已中止')
    if pattern_id != original_id and pattern_id in other_ids:
        raise ValueError(f'新动作 ID "{pattern_id}" 已存在于注册文件中')

    args = matches[0]
    replacements = [
        (args[id_idx][1], args[id_idx][2], f'"{pattern_id}"'),
        (args[sig_idx][1], args[sig_idx][2], f'"{signature}"'),
        (args[dir_idx][1], args[dir_idx][2], f"HexDir.{start_dir}"),
        (args[op_idx][1], args[op_idx][2], op_expr),
    ]
    updated = text
    for s, e, rep in sorted(replacements, key=lambda x: x[0], reverse=True):
        updated = updated[:s] + rep + updated[e:]

    if op_import.strip():
        updated = insert_import_line(updated, op_import, semicolon=True)
    return updated
