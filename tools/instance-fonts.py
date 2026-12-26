#!/usr/bin/env python3
"""Make the reading fonts in core/designsystem/src/main/res/font from their upstream files.

Upstream publishes Bricolage Grotesque and Instrument Sans with a width axis, and Bricolage with one
for optical size too. The apps only change the weight, so the other axes are pinned here and what is
left is one small file per style. The weight axis, the layout tables and the name records stay.

    python3 tools/instance-fonts.py DIR      # needs fonttools

DIR holds the variable files of https://github.com/google/fonts under ofl/bricolagegrotesque and
ofl/instrumentsans, with the names below. They are checked against the pinned SHA-256, so the result
is always the same bytes. The output is committed; the build never runs this.
"""

import hashlib
import sys
from pathlib import Path

from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

OUT = Path(__file__).resolve().parent.parent / "core/designsystem/src/main/res/font"

FONTS = [
    (
        "BricolageGrotesque[opsz,wdth,wght].ttf",
        "413e7357809ddd12fd80a96a8a396de0e401638d4acd3cb3e37532f0472ac682",
        {"wdth": 100, "opsz": 32},
        "bricolage_grotesque.ttf",
    ),
    (
        "InstrumentSans[wdth,wght].ttf",
        "b24f1812584816958afcf22e22d08e44318c5e51651e25d2438efdde389b33b1",
        {"wdth": 100},
        "instrument_sans.ttf",
    ),
    (
        "InstrumentSans-Italic[wdth,wght].ttf",
        "a74203cc5066a3b2f8de1a7b0887ef897773c2319dc86c911f8e85350cde0d07",
        {"wdth": 100},
        "instrument_sans_italic.ttf",
    ),
]


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    source = Path(sys.argv[1])
    for name, expected, pinned, output in FONTS:
        path = source / name
        actual = hashlib.sha256(path.read_bytes()).hexdigest()
        if actual != expected:
            sys.exit(f"{name}: SHA-256 is {actual}, expected {expected}")
        # The upstream timestamp stays, or every run would give different bytes.
        font = TTFont(path, recalcTimestamp=False)
        instancer.instantiateVariableFont(font, pinned, inplace=True)
        font.save(OUT / output)
        print(f"{output}: {(OUT / output).stat().st_size} bytes")


if __name__ == "__main__":
    main()
