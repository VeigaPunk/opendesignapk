#!/usr/bin/env python3
"""Deterministically subset the eight bundled JetBrains Mono Nerd Font Mono NL weights.

The upstream Nerd Font files carry 12,226 cmap codepoints each, 10,610 of them Nerd Font
icon glyphs in the Unicode Private Use Areas (U+E000-U+F8FF and U+F0000-U+10FFFD). The
app renders its interface with Compose vector icons and has no PUA codepoints in any
shipped source or resource, so those icon glyphs are dead weight in the APK. This script
keeps every non-PUA BMP codepoint (1,570 per weight, the same coverage as the upstream
font for normal Unicode text) plus any PUA codepoint actually referenced by shipped
sources, preserving hinting, layout tables, the .notdef outline and every platform-3
name record (family, copyright, trademark, OFL notice, URL).

The eight subset TTFs are committed under core/designsystem/src/main/res/font/ so the
release build never depends on fontTools. The full upstream v3.5.1 weights remain in git
history at tag v0.1.3; the script reads them with `git show` and verifies their SHA-256
against the pins below. Use --source-dir to point at the same files from an unpacked
upstream release instead.

Regenerate:
    python3 tools/subset-fonts.py

Verify the committed files are the deterministic output (CI / release preflight):
    python3 tools/subset-fonts.py --check

Requires fontTools (tested with 4.67.0 on Python 3.14.8; the explicit name-table flags
below were verified to produce byte-identical output with fontTools 4.69.1). Do not pass
--recalc-timestamp: head.modified stays at the upstream value, so repeated runs are
byte-identical. Drop from emulator spot-checks: · — … → × – • − ≤ € £ and Latin/Greek/
Cyrillic/diacritic text; anything outside the bundled map falls back to the system font
in Compose.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

from fontTools.ttLib import TTFont

REPO_ROOT = Path(__file__).resolve().parent.parent
FONT_REL_DIR = Path("core/designsystem/src/main/res/font")
FONT_DIR = REPO_ROOT / FONT_REL_DIR

# Full upstream files are the release artifacts committed at tag v0.1.3 (they predate
# subsetting). Pin both the ref and the exact bytes so a regenerated subset is auditable.
DEFAULT_GIT_REF = "v0.1.3"
UPSTREAM_SHA256 = {
    "jetbrains_mono_nl_regular.ttf": "d9a80146bbf2ff23b187316a3e82ee2a2ceab8220267fe09ac150ca46ab2c3bd",
    "jetbrains_mono_nl_italic.ttf": "336a3cef8770dab01c0fc9c6bb0c0473bfa82f90a4033fde2cc52d8aa410528c",
    "jetbrains_mono_nl_medium.ttf": "609259fa79a9e08721a2af1e71f7fa3009d374f890372c9d2816994cef683283",
    "jetbrains_mono_nl_medium_italic.ttf": "7bc728ba1152a5f420055fc44ae286b51c39c89d74f96dfb017b00f46952979f",
    "jetbrains_mono_nl_semibold.ttf": "1aa9684d0157dfad4bcfdcff6cde8f4c86b0929437502892dfa643901f8b878c",
    "jetbrains_mono_nl_semibold_italic.ttf": "6326e5f936bc5aa5e7146007123a9d794fc72cd99cd2cb7c907f0b008b28f4c8",
    "jetbrains_mono_nl_bold.ttf": "f799fc4b215c7b7254bf6cee51c0bce122ac684b53b46fd3cb83d408a0ccf385",
    "jetbrains_mono_nl_bold_italic.ttf": "28ce03bcaf808f7fa64dcce6facb00319083bdb04cc4f61d41b9f6ad8f20c3e8",
}
FONTS = tuple(UPSTREAM_SHA256)

TEXT_SUFFIXES = {
    ".kt", ".kts", ".xml", ".json", ".md", ".txt", ".html", ".htm", ".js", ".css",
    ".svg", ".properties", ".toml", ".yaml", ".yml",
}
ESCAPE_SUFFIXES = {".kt", ".kts", ".xml", ".json", ".html", ".htm"}
SKIP_DIRS = {".git", ".gradle", "build", ".idea", ".kotlin", "__pycache__"}

# FontTools flags validated by recon 09: keep hinting and layout tables, keep every
# name/licence record, keep .notdef and recommended glyphs; no --glyph-names (Android
# ignores Photoshop glyph names and dropping them saves ~60 KB compressed), no timestamp
# recalculation.
SUBSET_FLAGS = (
    "--recommended-glyphs",
    "--notdef-outline",
    "--name-IDs=*",
    "--name-languages=*",
)


def is_pua(cp: int) -> bool:
    return (
        0xE000 <= cp <= 0xF8FF
        or 0xE0000 <= cp <= 0xE007F
        or 0xF0000 <= cp <= 0x10FFFD
    )


def iter_src_main_dirs() -> list[Path]:
    dirs: list[Path] = []
    for root, children, _files in os.walk(REPO_ROOT):
        children[:] = sorted(c for c in children if c not in SKIP_DIRS)
        root_path = Path(root)
        if root_path.name == "src" and "main" in children:
            dirs.append(root_path / "main")
            children.remove("main")
    return sorted(dirs)


def scan_source_codepoints() -> tuple[set[int], int, int]:
    """Every printable codepoint and escape used by shipped main sources/resources."""
    chars: set[int] = set()
    files = 0
    non_ascii: set[int] = set()
    for src_main in iter_src_main_dirs():
        for path in sorted(src_main.rglob("*")):
            if not path.is_file() or path.suffix.lower() not in TEXT_SUFFIXES:
                continue
            try:
                text = path.read_text(encoding="utf-8")
            except (OSError, UnicodeDecodeError):
                continue
            files += 1
            for ch in text:
                cp = ord(ch)
                if cp >= 0x20 and cp != 0x7F:
                    chars.add(cp)
                    if cp > 0x7F:
                        non_ascii.add(cp)
            if path.suffix.lower() in ESCAPE_SUFFIXES:
                for match in re.finditer(r"\\u([0-9A-Fa-f]{4})", text):
                    cp = int(match.group(1), 16)
                    if cp >= 0x20 and cp != 0x7F:
                        chars.add(cp)
                        if cp > 0x7F:
                            non_ascii.add(cp)
                for match in re.finditer(r"&#x([0-9A-Fa-f]+);|&#([0-9]+);", text):
                    cp = int(match.group(1), 16) if match.group(1) else int(match.group(2))
                    if cp >= 0x20 and cp != 0x7F:
                        chars.add(cp)
                        if cp > 0x7F:
                            non_ascii.add(cp)
    return chars, files, len(non_ascii)


def load_sources(source_dir: Path | None, git_ref: str) -> dict[str, bytes]:
    sources: dict[str, bytes] = {}
    for name, expected in UPSTREAM_SHA256.items():
        if source_dir is not None:
            path = source_dir / name
            if not path.is_file():
                raise SystemExit(f"error: {path} does not exist")
            data = path.read_bytes()
        else:
            rel = (FONT_REL_DIR / name).as_posix()
            try:
                data = subprocess.check_output(
                    ["git", "-C", str(REPO_ROOT), "show", f"{git_ref}:{rel}"],
                    stderr=subprocess.PIPE,
                )
            except subprocess.CalledProcessError as exc:
                raise SystemExit(
                    f"error: cannot read {rel} from git ref {git_ref!r}: "
                    f"{exc.stderr.decode(errors='replace').strip()}\n"
                    "Pass --source-dir DIR with the upstream v3.5.1 TTFs or --git-ref REF "
                    "for a commit that still carries the full fonts."
                ) from None
        got = hashlib.sha256(data).hexdigest()
        if got != expected:
            raise SystemExit(
                f"error: {name} source SHA-256 {got} does not match the pinned "
                f"upstream {expected}"
            )
        sources[name] = data
    return sources


def format_unicodes(cps: list[int]) -> str:
    ranges: list[tuple[int, int]] = []
    start = prev = cps[0]
    for cp in cps[1:]:
        if cp == prev + 1:
            prev = cp
        else:
            ranges.append((start, prev))
            start = prev = cp
    ranges.append((start, prev))
    return ",".join(
        f"U+{a:04X}" if a == b else f"U+{a:04X}-{b:04X}" for a, b in ranges
    )


def selected_codepoints(source_cmap: dict[int, str], scanned: set[int]) -> list[int]:
    selected = {
        cp for cp in source_cmap if cp <= 0xFFFF and not 0xE000 <= cp <= 0xF8FF
    }
    # Never drop a glyph a shipped source actually references, even if it is PUA or
    # supplementary; today that adds nothing (0 PUA / 0 supplementary in app sources).
    selected.update(cp for cp in scanned if cp in source_cmap)
    return sorted(selected)


def subset_one(source_path: Path, output_path: Path, unicodes: str) -> None:
    command = [
        sys.executable,
        "-m",
        "fontTools.subset",
        str(source_path),
        f"--unicodes={unicodes}",
        f"--output-file={output_path}",
        *SUBSET_FLAGS,
    ]
    result = subprocess.run(command, capture_output=True, text=True)
    if result.returncode != 0:
        raise SystemExit(
            f"error: fontTools.subset failed for {source_path.name}:\n"
            f"{result.stdout}{result.stderr}"
        )


def verify_subset(
    name: str,
    source_path: Path,
    output_path: Path,
    scanned: set[int],
) -> dict[str, int | str | list[int]]:
    source = TTFont(source_path)
    subset = TTFont(output_path)
    source_cmap = source.getBestCmap() or {}
    subset_cmap = subset.getBestCmap() or {}

    scanned_supported = {cp for cp in scanned if cp in source_cmap}
    required = set(selected_codepoints(source_cmap, scanned))
    missing = sorted(required - set(subset_cmap))
    if missing:
        raise SystemExit(
            f"error: {name} is missing required codepoints: "
            + ", ".join(f"U+{cp:04X}" for cp in missing[:20])
        )
    unsupported = sorted(cp for cp in scanned if cp not in source_cmap)
    if unsupported:
        raise SystemExit(
            f"error: shipped source uses characters absent from the upstream font: "
            + ", ".join(f"U+{cp:04X}" for cp in unsupported[:20])
        )
    pua_used = [cp for cp in scanned_supported if is_pua(cp)]
    if not pua_used:
        leaked_pua = [cp for cp in subset_cmap if is_pua(cp)]
        if leaked_pua:
            raise SystemExit(
                f"error: {name} still contains {len(leaked_pua)} PUA codepoints"
            )

    source_names = {
        (rec.nameID, rec.platformID, rec.platEncID, rec.langID): rec.toUnicode()
        for rec in source["name"].names
    }
    subset_names = {
        (rec.nameID, rec.platformID, rec.platEncID, rec.langID): rec.toUnicode()
        for rec in subset["name"].names
    }
    # Keep every Windows/Unicode name record (family, copyright, trademark, OFL notice
    # and URL) byte-for-byte equal to the upstream naming; legacy Mac records are dropped
    # by fontTools' default name-legacy=false, as in the measured recon recipe.
    for key, value in source_names.items():
        if key[1] == 3 and subset_names.get(key) != value:
            raise SystemExit(
                f"error: {name} changed or dropped name record {key}: "
                f"{value!r} -> {subset_names.get(key)!r}"
            )
    for name_id in (0, 1, 2, 3, 4, 5, 6, 7, 13, 14, 16):
        if not any(k[0] == name_id for k in subset_names):
            raise SystemExit(f"error: {name} lost nameID {name_id}")

    for table, attrs in (
        ("head", ("unitsPerEm",)),
        ("hhea", ("ascent", "descent", "lineGap")),
        ("OS/2", ("usWeightClass", "fsSelection", "sTypoAscender", "sTypoDescender")),
    ):
        for attr in attrs:
            if getattr(source[table], attr) != getattr(subset[table], attr):
                raise SystemExit(
                    f"error: {name} changed {table}.{attr}: "
                    f"{getattr(source[table], attr)} -> {getattr(subset[table], attr)}"
                )

    return {
        "source_cps": len(source_cmap),
        "subset_cps": len(subset_cmap),
        "subset_glyphs": len(subset.getGlyphOrder()),
        "missing": 0,
        "scanned_present": len(scanned_supported),
        "pua_in_subset": 0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    parser.add_argument(
        "--source-dir",
        type=Path,
        help="directory holding the eight full upstream TTFs with the repository filenames "
        "(default: extract them from the git ref below)",
    )
    parser.add_argument(
        "--git-ref",
        default=DEFAULT_GIT_REF,
        help=f"git ref holding the full upstream TTFs (default: {DEFAULT_GIT_REF})",
    )
    parser.add_argument(
        "--check",
        action="store_true",
        help="regenerate into a temporary directory and verify the committed subsets match",
    )
    args = parser.parse_args()

    scanned, scanned_files, scanned_non_ascii = scan_source_codepoints()
    sources = load_sources(args.source_dir, args.git_ref)
    font_dir = FONT_DIR
    font_dir.mkdir(parents=True, exist_ok=True)
    tools_dir = Path(__file__).resolve().parent

    old_sizes = {
        name: (font_dir / name).stat().st_size if (font_dir / name).is_file() else 0
        for name in FONTS
    }
    outputs: dict[str, bytes] = {}
    stats: dict[str, dict] = {}
    with tempfile.TemporaryDirectory(prefix=".subset-fonts-", dir=tools_dir) as tmp:
        tmp_dir = Path(tmp)
        source_dir_tmp = tmp_dir / "upstream"
        out_dir = tmp_dir / "subset"
        source_dir_tmp.mkdir()
        out_dir.mkdir()
        for name in FONTS:
            source_path = source_dir_tmp / name
            source_path.write_bytes(sources[name])
            with TTFont(source_path, lazy=True) as probe:
                source_cmap = probe.getBestCmap() or {}
            unicodes = format_unicodes(selected_codepoints(source_cmap, scanned))
            output_path = out_dir / name
            subset_one(source_path, output_path, unicodes)
            stats[name] = verify_subset(name, source_path, output_path, scanned)
            outputs[name] = output_path.read_bytes()

    if args.check:
        mismatched = [
            name for name in FONTS
            if not (font_dir / name).is_file()
            or (font_dir / name).read_bytes() != outputs[name]
        ]
        if mismatched:
            for name in mismatched:
                print(f"MISMATCH {name}", file=sys.stderr)
            raise SystemExit(
                "error: committed font subsets do not match deterministic regeneration; "
                "run python3 tools/subset-fonts.py"
            )
        print(
            f"OK: {len(FONTS)} committed font subsets match deterministic regeneration "
            f"({sum(len(v) for v in outputs.values()):,} B raw)"
        )
    else:
        for name in FONTS:
            target = font_dir / name
            tmp_target = target.with_name(f".{name}.tmp")
            tmp_target.write_bytes(outputs[name])
            os.replace(tmp_target, target)

    pua_used = sorted(cp for cp in scanned if is_pua(cp))
    total_before = sum(old_sizes.values())
    total_after = sum(len(v) for v in outputs.values())
    print(
        f"scanned {scanned_files} shipped source/resource files: "
        f"{len(scanned)} printable codepoints ({scanned_non_ascii} non-ASCII), "
        f"PUA used: {len(pua_used)}"
    )
    for name in FONTS:
        st = stats[name]
        print(
            f"  {name}: {old_sizes[name]:,} -> {len(outputs[name]):,} B "
            f"(cmap {st['source_cps']} -> {st['subset_cps']}, "
            f"{st['subset_glyphs']} glyphs, required missing={st['missing']}, "
            f"pua={st['pua_in_subset']})"
        )
    if not args.check:
        print(f"total: {total_before:,} -> {total_after:,} B raw")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
