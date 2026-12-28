#!/usr/bin/env python3
"""Draws an app icon for iPhone from the launcher icon's vector paths.  Usage: icon.py FOREGROUND_XML BACKGROUND FOREGROUND OUT.png"""
import re, sys
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw

A = "{http://schemas.android.com/apk/res/android}"
SIZE, OVER = 1024, 4


def outlines(data):
    parts, now, start, at = [], [], (0, 0), (0, 0)
    for command, rest in re.findall(r"([MLHVCZ])([^MLHVCZ]*)", data):
        n = [float(x) for x in re.findall(r"-?\d*\.?\d+", rest)]
        if command == "M":
            at = start = (n[0], n[1]); now = [at]
            for i in range(2, len(n), 2):
                at = (n[i], n[i + 1]); now.append(at)
        elif command == "L":
            for i in range(0, len(n), 2):
                at = (n[i], n[i + 1]); now.append(at)
        elif command == "H":
            at = (n[-1], at[1]); now.append(at)
        elif command == "V":
            at = (at[0], n[-1]); now.append(at)
        elif command == "C":
            for i in range(0, len(n), 6):
                (x0, y0), (x1, y1, x2, y2, x3, y3) = at, n[i:i + 6]
                for step in range(1, 65):
                    t = step / 64; u = 1 - t
                    now.append((u**3 * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t**3 * x3, u**3 * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t**3 * y3))
                at = (x3, y3)
        else:
            parts.append(now); now = []; at = start
    return parts


source, back, front, out = sys.argv[1:]
root = ET.parse(source).getroot()
side = SIZE * OVER
image = Image.new("RGB", (side, side), back)
draw = ImageDraw.Draw(image)
group = root.find("group")
scale, move = float(group.get(A + "scaleX")), float(group.get(A + "translateX"))
# A launcher shows the middle 72 of 108 units.
place = lambda p: tuple((v * scale + move - 18) / 72 * side for v in p)
for path in group.findall("path"):
    for index, outline in enumerate(outlines(path.get(A + "pathData"))):
        hole = index % 2 and path.get(A + "fillType") == "evenOdd"
        draw.polygon([place(p) for p in outline], fill=back if hole else front)
image.resize((SIZE, SIZE), Image.LANCZOS).save(out)
