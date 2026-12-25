#!/usr/bin/env python3
"""Check relative Markdown links and GitHub heading anchors in a repository.

Usage (from the repo root):
    python tools/checks/check-markdown-links.py [PATH ...]
    python tools/checks/check-markdown-links.py --self-test

Defaults to every *.md file under the current directory. External links
(http/https/mailto/tel/data) are skipped. Relative file targets and
same-document/cross-document anchors are validated. Anchors use GitHub-style
heading slugs: lowercase, punctuation stripped except `-` and `_`, spaces
become `-`, and duplicate headings receive `-1`, `-2`, ... suffixes. Fenced
code blocks and inline code are ignored when collecting anchors and fenced
code blocks are ignored when collecting headings. Exits 0 when no broken
relative link or anchor is found, 1 otherwise.
"""
from __future__ import annotations

import argparse
import re
import sys
import tempfile
import unicodedata
import urllib.parse
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path

LINK_RE = re.compile(r"!?\[[^\]]*\]\(([^)\s]+)(?:\s+\"[^\"]*\")?\)")
REF_DEF_RE = re.compile(r"^\s{0,3}\[[^\]]+\]:\s*(\S+)", re.MULTILINE)
FENCE_RE = re.compile(r"^ {0,3}(`{3,}|~{3,})")
HEADING_RE = re.compile(r"^ {0,3}(#{1,6})(?:[ \t]+(.*?))?[ \t]*$")
SKIP_PREFIXES = ("http://", "https://", "mailto:", "tel:", "data:", "//")
SKIP_DIRS = frozenset({"node_modules", ".git", ".tmp", "target", "build", ".claude", ".pytest_cache"})


def iter_markdown_files(paths: list[Path]) -> list[Path]:
    files: list[Path] = []
    for raw in paths:
        path = Path(raw)
        if path.is_dir():
            files.extend(sorted(
                p for p in path.rglob("*.md")
                if p.is_file() and not SKIP_DIRS.intersection(p.parts)
            ))
        elif path.is_file():
            files.append(path)
        else:
            print(f"SKIP (not found): {path}", file=sys.stderr)
    return files


def extract_links(text: str) -> list[tuple[str, str | None]]:
    """Return (relative_path_or_empty, anchor_or_None) for non-external links."""
    found = LINK_RE.findall(text)
    found.extend(REF_DEF_RE.findall(text))
    result: list[tuple[str, str | None]] = []
    for target in found:
        target = target.strip().strip("<>")
        # Drop angle-bracket autolinks such as <https://...>.
        if target.startswith("<") and target.endswith(">"):
            target = target[1:-1]
        if not target or target.startswith(SKIP_PREFIXES):
            continue
        anchor: str | None = None
        if "#" in target:
            path_part, anchor_part = target.split("#", 1)
            anchor = anchor_part or None
        else:
            path_part = target
        path_part = path_part.split("?", 1)[0]
        if path_part:
            result.append((path_part, anchor))
        elif anchor is not None:
            result.append(("", anchor))
    return result


def targets(text: str) -> list[str]:
    """Relative link paths (kept separate for compatibility with the old count)."""
    return [path_part for path_part, _anchor in extract_links(text) if path_part]


def mask_code(text: str) -> str:
    """Blank fenced code blocks and inline code spans, preserving line count."""
    masked_lines: list[str] = []
    fence: tuple[str, int] | None = None
    for line in text.splitlines():
        fence_match = FENCE_RE.match(line)
        if fence_match:
            token = fence_match.group(1)
            if fence is None:
                fence = (token[0], len(token))
            elif token[0] == fence[0] and len(token) >= fence[1]:
                fence = None
            masked_lines.append("")
            continue
        if fence is not None:
            masked_lines.append("")
            continue
        masked = re.sub(r"(`+).+?\1", lambda m: " " * len(m.group(0)), line)
        masked_lines.append(masked)
    return "\n".join(masked_lines)


def inline_heading_text(text: str) -> str:
    """Reduce inline Markdown in a heading to its rendered text."""
    text = re.sub(r"`([^`]*)`", r"\1", text)
    text = re.sub(r"!\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)
    text = re.sub(r"<[^>]+>", "", text)
    text = re.sub(r"\\([\\`*_{}\[\]()#+\-.!~])", r"\1", text)
    text = re.sub(r"[*~]", "", text)
    text = re.sub(r"(?<!\w)_([^_]+)_(?!\w)", r"\1", text)
    return text


def github_slug(text: str) -> str:
    text = inline_heading_text(text).strip().lower()
    chars: list[str] = []
    for char in text:
        if char == " ":
            chars.append("-")
        elif char in "-_" or char.isalnum() or unicodedata.category(char).startswith("M"):
            chars.append(char)
    return "".join(chars)


def headings(text: str) -> list[str]:
    result: list[str] = []
    fence: tuple[str, int] | None = None
    for line in text.splitlines():
        fence_match = FENCE_RE.match(line)
        if fence_match:
            token = fence_match.group(1)
            if fence is None:
                fence = (token[0], len(token))
            elif token[0] == fence[0] and len(token) >= fence[1]:
                fence = None
            continue
        if fence is not None:
            continue
        heading_match = HEADING_RE.match(line)
        if not heading_match:
            continue
        content = heading_match.group(2) or ""
        content = re.sub(r"[ \t]+#+[ \t]*$", "", content)
        result.append(content)
    return result


def heading_slugs(text: str) -> set[str]:
    slugs: set[str] = set()
    counts: dict[str, int] = {}
    for heading in headings(text):
        base = github_slug(heading)
        if not base:
            continue
        occurrence = counts.get(base, 0)
        slug = base if occurrence == 0 else f"{base}-{occurrence}"
        while slug in slugs:
            occurrence += 1
            slug = f"{base}-{occurrence}"
        counts[base] = occurrence + 1
        slugs.add(slug)
    return slugs


def check_paths(paths: list[Path]) -> tuple[int, int, int, list[str]]:
    files = iter_markdown_files(paths)
    slug_cache: dict[Path, set[str]] = {}
    broken: list[str] = []
    checked = 0
    anchor_checked = 0

    def slugs_for(md: Path) -> set[str]:
        resolved = md.resolve()
        if resolved not in slug_cache:
            slug_cache[resolved] = heading_slugs(resolved.read_text(encoding="utf-8", errors="replace"))
        return slug_cache[resolved]

    for md in files:
        text = md.read_text(encoding="utf-8", errors="replace")
        for target in targets(text):
            checked += 1
            resolved = (md.parent / target).resolve()
            if not resolved.exists():
                broken.append(f"BROKEN {md}: {target}")

        masked = mask_code(text)
        for relative, anchor in extract_links(masked):
            if anchor is None:
                continue
            if relative:
                resolved = (md.parent / relative).resolve()
                if not resolved.is_file() or resolved.suffix.lower() != ".md":
                    continue  # missing files are reported above; non-Markdown targets are not checked
                anchor_doc = resolved
            else:
                anchor_doc = md
            anchor_checked += 1
            decoded = urllib.parse.unquote(anchor)
            if decoded not in slugs_for(anchor_doc):
                label = f"{relative}#{anchor}" if relative else f"#{anchor}"
                broken.append(f"BROKEN ANCHOR {md}: {label}")

    return checked, anchor_checked, len(files), broken


def run_self_test() -> int:
    failures = 0

    def expect(name: str, condition: bool, detail: str = "") -> None:
        nonlocal failures
        if not condition:
            failures += 1
            print(f"SELF-TEST FAIL {name}: {detail}")

    expect(
        "slug punctuation",
        github_slug("Streaks - `/api/v1/streaks` and `/api/v1/conversations/{id}/streak`")
        == "streaks---apiv1streaks-and-apiv1conversationsidstreak",
        github_slug("Streaks - `/api/v1/streaks` and `/api/v1/conversations/{id}/streak`"),
    )
    expect("slug parentheses", github_slug("Data model (Flyway V100)") == "data-model-flyway-v100")
    expect("slug unicode", github_slug("Tiếng Việt") == "tiếng-việt", github_slug("Tiếng Việt"))

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        other = root / "other.md"
        other.write_text(
            "# Other\n\n## Data model (Flyway V100)\n\n## Repeated\n\n## Repeated\n",
            encoding="utf-8",
        )
        doc = root / "doc.md"
        good = (
            "# Title\n\n"
            "## Streaks - `/api/v1/streaks` and `/api/v1/conversations/{id}/streak`\n\n"
            "## Repeated\n\n## Repeated\n\n"
            "[self](#streaks---apiv1streaks-and-apiv1conversationsidstreak)\n"
            "[dup](#repeated-1)\n"
            "[cross](other.md#data-model-flyway-v100)\n"
            "```md\n[ignored](#not-a-heading)\n```\n"
            "`[ignored](#also-not-a-heading)`\n"
        )
        doc.write_text(good, encoding="utf-8")
        out = StringIO()
        with redirect_stdout(out):
            code = check_cli([str(root)])
        expect("valid anchors pass", code == 0, out.getvalue())

        bad = good + "[bad](#streaks--apiv1streaks-and-apiv1conversationsidstreak)\n[bad2](other.md#data-model-flyway-v49)\n"
        doc.write_text(bad, encoding="utf-8")
        out = StringIO()
        with redirect_stdout(out):
            code = check_cli([str(root)])
        expect("broken anchors fail", code == 1, out.getvalue())
        expect("broken anchor reported", "BROKEN ANCHOR" in out.getvalue(), out.getvalue())

        doc.write_text(good + "[missing](missing.md)\n", encoding="utf-8")
        out = StringIO()
        with redirect_stdout(out):
            code = check_cli([str(root)])
        expect("relative links still fail", code == 1 and "BROKEN " in out.getvalue(), out.getvalue())

    print("SELF-TEST PASS" if failures == 0 else f"SELF-TEST FAILURES={failures}")
    return 0 if failures == 0 else 1


def check_cli(raw_paths: list[str]) -> int:
    paths = [Path(raw) for raw in raw_paths] or [Path(".")]
    checked, anchor_checked, file_count, broken = check_paths(paths)
    for line in broken:
        print(line)
    print(f"checked {checked} relative links and {anchor_checked} anchors in {file_count} markdown files")
    if broken:
        print(f"FAIL: {len(broken)} broken link(s) or anchor(s)")
        return 1
    print("PASS: no broken relative links or anchors")
    return 0


def main(argv: list[str]) -> int:
    if len(argv) > 1 and argv[1] == "--self-test":
        return run_self_test()
    parser = argparse.ArgumentParser(description="Check relative Markdown links and anchors in files or directories.")
    parser.add_argument("paths", nargs="*", type=Path, help="Markdown file or directory (default: current tree)")
    parsed = parser.parse_args(argv[1:])
    return check_cli([str(path) for path in parsed.paths])


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
