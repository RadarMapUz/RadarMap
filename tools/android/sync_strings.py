#!/usr/bin/env python3
"""Конвертер локализации Shared/Localizable.xcstrings -> Android strings.xml (ru + uz).

Генерирует:
  - android/core/designsystem/src/main/res/values/strings.xml     (базовый ru + app_name)
  - android/core/designsystem/src/main/res/values-ru/strings.xml  (явный ru)
  - android/core/designsystem/src/main/res/values-uz/strings.xml  (uz)
  - tools/android/strings_index.json                              (iOS-ключ -> Android res id)
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
XCSTRINGS = os.path.join(REPO, "Shared", "Localizable.xcstrings")
RES_ROOT = os.path.join(REPO, "android", "core", "designsystem", "src", "main", "res")
INDEX_OUT = os.path.join(HERE, "strings_index.json")

CYR_TO_LAT = {
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "yo",
    "ж": "zh", "з": "z", "и": "i", "й": "y", "к": "k", "л": "l", "м": "m",
    "н": "n", "о": "o", "п": "p", "р": "r", "с": "s", "т": "t", "у": "u",
    "ф": "f", "х": "h", "ц": "ts", "ч": "ch", "ш": "sh", "щ": "sch", "ъ": "",
    "ы": "y", "ь": "", "э": "e", "ю": "yu", "я": "ya",
}

FORMAT_SPEC = re.compile(
    r"%(?:(?P<pos>\d+)\$)?(?P<flags>[-+# 0,(]*)(?P<width>\d+)?(?P<prec>\.\d+)?(?P<len>ll|l|h)?(?P<conv>[@diouxXfFeEgGaAcCsSp%])"
)


def slugify(key: str) -> str:
    low = key.lower()
    out = []
    for ch in low:
        if ch in CYR_TO_LAT:
            out.append(CYR_TO_LAT[ch])
        elif "a" <= ch <= "z" or "0" <= ch <= "9":
            out.append(ch)
        else:
            out.append("_")
    slug = re.sub(r"_+", "_", "".join(out)).strip("_")
    if len(slug) > 36:
        slug = slug[:36].rstrip("_")
    if not slug or not slug[0].isalpha():
        slug = f"k_{slug}" if slug else "k"
    digest = hashlib.sha256(key.encode("utf-8")).hexdigest()[:6]
    return f"{slug}_{digest}"


def convert_format(text: str) -> tuple[str, bool]:
    """Convert Apple printf format specifiers to Android Formatter specifiers.

    Returns (converted_text, has_format_args).
    """
    matches = list(FORMAT_SPEC.finditer(text))
    real_matches = [m for m in matches if m.group("conv") != "%"]
    non_positional = [m for m in real_matches if m.group("pos") is None]
    need_numbering = len(non_positional) > 1

    parts: list[str] = []
    last = 0
    auto_idx = 1
    for m in matches:
        parts.append(text[last:m.start()])
        last = m.end()
        conv = m.group("conv")
        if conv == "%":
            parts.append("%%")
            continue
        pos = m.group("pos")
        if pos is None and need_numbering:
            pos_str = f"{auto_idx}$"
            auto_idx += 1
        elif pos is not None:
            pos_str = f"{pos}$"
        else:
            pos_str = ""
        flags = m.group("flags") or ""
        width = m.group("width") or ""
        prec = m.group("prec") or ""
        android_conv = "s" if conv == "@" else conv
        parts.append(f"%{pos_str}{flags}{width}{prec}{android_conv}")
    parts.append(text[last:])
    return "".join(parts), len(real_matches) > 0


def escape_android_xml(text: str) -> str:
    """Escape text for Android strings.xml (AAPT2 safe)."""
    # Escape backslashes first, then newlines/tabs, then quotes, then XML entities
    s = text.replace("\\", "\\\\")
    s = s.replace("\n", "\\n").replace("\t", "\\t")
    s = s.replace("'", "\\'").replace('"', '\\"')
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    if s.startswith("@") or s.startswith("?"):
        s = "\\" + s
    # Preserve leading/trailing whitespace if any
    if s and (s[0] == " " or s[-1] == " "):
        s = f'"{s}"'
    return s


def has_bare_percent(text: str) -> bool:
    stripped = FORMAT_SPEC.sub("", text)
    return "%" in stripped


def extract_entry(key: str, entry: dict) -> tuple[bool, dict[str, str | dict[str, str]]]:
    """Return (is_plural, {'ru': ..., 'uz': ...})."""
    locs = entry.get("localizations", {})
    ru_loc = locs.get("ru")
    uz_loc = locs.get("uz")
    is_plural = bool(
        (ru_loc and "variations" in ru_loc and "plural" in ru_loc["variations"])
        or (uz_loc and "variations" in uz_loc and "plural" in uz_loc["variations"])
    )
    if is_plural:
        ru_forms: dict[str, str] = {}
        if ru_loc and "variations" in ru_loc:
            for form, fv in ru_loc["variations"]["plural"].items():
                ru_forms[form] = fv["stringUnit"]["value"]
        else:
            val = ru_loc["stringUnit"]["value"] if ru_loc and "stringUnit" in ru_loc else key
            ru_forms["other"] = val

        uz_forms: dict[str, str] = {}
        if uz_loc and "variations" in uz_loc:
            for form, fv in uz_loc["variations"]["plural"].items():
                uz_forms[form] = fv["stringUnit"]["value"]
        elif uz_loc and "stringUnit" in uz_loc:
            uz_forms["other"] = uz_loc["stringUnit"]["value"]
        else:
            uz_forms["other"] = ru_forms.get("other", key)
        return True, {"ru": ru_forms, "uz": uz_forms}

    ru_val = ru_loc["stringUnit"]["value"] if ru_loc and "stringUnit" in ru_loc else key
    uz_val = uz_loc["stringUnit"]["value"] if uz_loc and "stringUnit" in uz_loc else ru_val
    return False, {"ru": ru_val, "uz": uz_val}


def format_string_element(name: str, raw_text: str) -> str:
    converted, has_args = convert_format(raw_text)
    unformatted = (not has_args) and ("%" in converted)
    if unformatted:
        # Unescape any %% when formatted="false" so literal % is shown cleanly
        converted = converted.replace("%%", "%")
        attr = ' formatted="false"'
    else:
        if has_args and has_bare_percent(converted):
            # Escape stray % outside format specifiers inside a formatted string
            parts = []
            last = 0
            for m in FORMAT_SPEC.finditer(converted):
                parts.append(converted[last:m.start()].replace("%", "%%"))
                parts.append(m.group(0))
                last = m.end()
            parts.append(converted[last:].replace("%", "%%"))
            converted = "".join(parts)
        attr = ""
    escaped = escape_android_xml(converted)
    return f'    <string name="{name}"{attr}>{escaped}</string>'


def format_plural_element(name: str, forms: dict[str, str]) -> list[str]:
    order = ("zero", "one", "two", "few", "many", "other")
    lines = [f'    <plurals name="{name}">']
    for q in order:
        if q not in forms:
            continue
        converted, _has_args = convert_format(forms[q])
        escaped = escape_android_xml(converted)
        lines.append(f'        <item quantity="{q}">{escaped}</item>')
    lines.append("    </plurals>")
    return lines


def write_xml(path: str, lines: list[str]) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    header = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<!-- Сгенерировано tools/android/sync_strings.py из Shared/Localizable.xcstrings — руками не править. -->",
        "<resources>",
    ]
    footer = ["</resources>", ""]
    with open(path, "w", encoding="utf-8") as f:
        f.write("\n".join(header + lines + footer))


def main() -> int:
    with open(XCSTRINGS, "r", encoding="utf-8") as f:
        data = json.load(f)
    strings: dict[str, dict] = data["strings"]

    used_names: set[str] = {"app_name"}
    index: dict[str, dict[str, str]] = {}
    ru_lines: list[str] = ['    <string name="app_name" translatable="false">RadarMap</string>']
    ru_only_lines: list[str] = []
    uz_lines: list[str] = []

    str_count = 0
    plural_count = 0

    for key in sorted(strings.keys()):
        is_plural, values = extract_entry(key, strings[key])
        prefix = "p_" if is_plural else "s_"
        res_name = prefix + slugify(key)
        if res_name in used_names:
            raise ValueError(f"Resource name collision: {res_name} for {key!r}")
        used_names.add(res_name)

        if is_plural:
            plural_count += 1
            ru_block = format_plural_element(res_name, values["ru"])  # type: ignore[arg-type]
            uz_block = format_plural_element(res_name, values["uz"])  # type: ignore[arg-type]
            ru_lines.extend(ru_block)
            ru_only_lines.extend(ru_block)
            uz_lines.extend(uz_block)
            index[key] = {"type": "plurals", "name": res_name}
        else:
            str_count += 1
            ru_el = format_string_element(res_name, values["ru"])  # type: ignore[arg-type]
            uz_el = format_string_element(res_name, values["uz"])  # type: ignore[arg-type]
            ru_lines.append(ru_el)
            ru_only_lines.append(ru_el)
            uz_lines.append(uz_el)
            index[key] = {"type": "string", "name": res_name}

    write_xml(os.path.join(RES_ROOT, "values", "strings.xml"), ru_lines)
    write_xml(os.path.join(RES_ROOT, "values-ru", "strings.xml"), ru_only_lines)
    write_xml(os.path.join(RES_ROOT, "values-uz", "strings.xml"), uz_lines)

    os.makedirs(os.path.dirname(INDEX_OUT), exist_ok=True)
    with open(INDEX_OUT, "w", encoding="utf-8") as f:
        json.dump(index, f, ensure_ascii=False, indent=2, sort_keys=True)

    print(
        f"sync_strings: {str_count} strings + {plural_count} plurals "
        f"(total {str_count + plural_count}) -> {RES_ROOT}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
