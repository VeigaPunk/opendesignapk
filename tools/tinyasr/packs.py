#!/usr/bin/env python3
"""Writes the list of languages that the apps can download, core/voice/.../Packs.kt, from TinyASR's own list.

Usage: packs.py COMMIT, a commit of https://huggingface.co/TelegramMessenger/TinyASR. The list names that commit, and
the size and checksum of every file, so an app never loads a file other than the one it was built for. Only entries
that the library built by build.sh can read (VERSION) are taken."""
import json, os, re, sys, urllib.request

VERSION = 10  # tinyasr_version() of the commit in build.sh
REPO = "https://huggingface.co"
NAME = "TelegramMessenger/TinyASR"
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "../../core/voice/src/main/kotlin/com/opdapk/core/voice/Packs.kt")


def get(path):
    with urllib.request.urlopen(f"{REPO}/{path}") as answer:
        return json.load(answer)


def main(commit):
    if not re.fullmatch("[0-9a-f]{40}", commit):
        sys.exit("The commit has to be given in full.")
    files = {f["path"]: f["lfs"] for f in get(f"api/models/{NAME}/tree/{commit}/models") if "lfs" in f}
    best = {}  # code -> entry; the highest version the library can read wins, then the first
    entries = get(f"{NAME}/resolve/{commit}/models.json")
    for entry in entries:
        if entry["version"] <= VERSION:
            for code in entry["languages"]:
                if code not in best or entry["version"] > best[code]["version"]:
                    best[code] = entry
    helpers, packs = {}, []
    for entry in entries:
        codes = [code for code in entry["languages"] if best.get(code) is entry]
        if not codes:
            continue
        path = "models/" + entry["model"].rsplit("/", 1)[1]
        name, lfs = path.removeprefix("models/").removesuffix(".gz"), files[path]
        if not re.fullmatch(r"[A-Za-z0-9._-]+", name) or not re.fullmatch("[0-9a-f]{64}", lfs["oid"]):
            sys.exit(f"{path} is not a name or checksum that belongs here")
        made = f'Pack("{name}", {lfs["size"]:_}, "{lfs["oid"]}"'
        if codes[0] in ("tinylid", "silero-vad", "tinypar"):
            helpers[codes[0]] = made + ")"
        else:
            packs.append(f"        {made}, listOf({', '.join(json.dumps(code, ensure_ascii=False) for code in codes)})),\n")
    with open(OUT, "w", encoding="utf-8") as out:
        out.write(f"""package com.opdapk.core.voice

// Written by tools/tinyasr/packs.py. Do not edit.

/** A file of [Packs] as it is downloaded: compressed, [size] bytes, for the languages [codes]. */
data class Pack(val name: String, val size: Long, val sha256: String, val codes: List<String> = emptyList())

object Packs {{
    const val COMMIT = "{commit}"
    const val ADDRESS = "{REPO}/{NAME}/resolve/$COMMIT/models/"

    /** Finds the speech in a recording. Every language needs it. */
    val speech = {helpers["silero-vad"]}

    /** Tells which language is spoken. */
    val detector = {helpers["tinylid"]}

    val languages = listOf(
{"".join(packs)}    )
}}
""")


if __name__ == "__main__":
    main(*sys.argv[1:])
