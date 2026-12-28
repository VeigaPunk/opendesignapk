#!/usr/bin/env python3
"""Copies the Android sources of an app to build/ported/NAME, changed as far as Kotlin for iPhone needs it.

Usage: port.py NAME OUT. The apps are described below; files under OVERRIDES take the place of the
Android file with the same path. A patch that no longer fits its file stops the build."""
import os, re, shutil, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CODER = "coder/src/main/kotlin/com/opdcode"

# name: (source folder, [paths to take], [paths to leave], overrides folder, {path: [(old, new)]})
PORTS = {
    "code-core": ("coder/src/main/kotlin", ["com/opdcode/engine", "com/opdcode/data"], ["com/opdcode/data/Covers.kt", "com/opdcode/data/SecretCipher.kt"], "ios/code-core/overrides", {
        "com/opdcode/engine/preview/Runner.kt": [("Runner::class.java.getResourceAsStream(\"/opdrun/$name\")", "opd.jvm.resource(\"opdrun/$name\")")],
        # The compiler trusts a null check less when the class comes from another module.
        "com/opdcode/engine/preview/PreviewServer.kt": [("!HostRule.isPrivateHost(target.host)", "!HostRule.isPrivateHost(target.host.orEmpty())")],
        "com/opdcode/data/UsageLedger.kt": [("LocalDate::now", "LocalDate.Companion::now")],
    }),
    "code-core-test": ("coder/src/test/kotlin", ["com/opdcode/engine", "com/opdcode/data"], [], None, {
        "com/opdcode/data/KeyRingTest.kt": [("AesGcm(KeyGenerator.getInstance(\"AES\").apply { init(256) }.generateKey())", "SealingCipher(SealingCipher.newKey())"), ("import javax.crypto.KeyGenerator\n", ""), ("(bytes.last() + 1).toByte()", "(bytes[bytes.size - 1] + 1).toByte()")],
    }),
}

# Tests of functions that live beside the screens.
ELSEWHERE = {"com/opdcode/data/UsageTest.kt": ["words for the meters"]}


def close_of(text, start):
    """The index after the brace that closes the one at start."""
    depth, at, quote = 0, start, None
    while at < len(text):
        if quote:
            if quote == '"' and text[at] == "\\":
                at += 1
            elif text.startswith(quote, at):
                at += len(quote) - 1
                quote = None
            elif text.startswith("${", at):
                at = close_of(text, at + 1) - 1
        elif text.startswith('"""', at):
            quote, at = '"""', at + 2
        elif text[at] == '"':
            quote = '"'
        elif text[at] == "'":
            at = text.index("'", at + (2 if text[at + 1] != "\\" else 3))
        elif text.startswith("//", at):
            at = text.index("\n", at)
        elif text.startswith("/*", at):
            at = text.index("*/", at) + 1
        elif text[at] in "({[":
            depth += 1
        elif text[at] in ")}]":
            depth -= 1
            if depth == 0:
                return at + 1
        at += 1
    raise SystemExit("unbalanced braces")


def synchronized(text, path):
    """@Synchronized only exists on the JVM; the body goes into a synchronized block instead."""
    while True:
        found = re.search(r"^( *)@Synchronized\n", text, re.M)
        if not found:
            return text
        indent, start = found.group(1), found.end()
        name = re.compile(r"\bfun\b[^(]*").search(text, start)
        after = close_of(text, name.end())
        shape = re.compile(r"(\s*:\s*[^={\n]+?)?\s*([={])\s*").match(text, after)
        if not shape:
            raise SystemExit(f"{path}: cannot read the function after @Synchronized")
        if shape.group(2) == "{":
            opening = shape.start(2)
            end = close_of(text, opening)
            returns = "return " if shape.group(1) else ""
            body = text[opening + 1:end - 1]
            body = body if returns else body
            text = text[:opening] + "{ " + ("synchronized(this) {" if not returns else "synchronized(this) {") + body + "} }" + text[end:]
        else:
            # An expression body: it ends at the first line that is not indented deeper than the function.
            line = text.index("\n", shape.end())
            if text[shape.end():line].rstrip().endswith(("{", "(")):
                line = close_of(text, text.index(text[shape.end():line].rstrip()[-1], line - 2 if text[line - 1] in "{(" else shape.end()))
            text = text[:shape.end()] + "synchronized(this) { " + text[shape.end():line] + " }" + text[line:]
        text = text[:found.start()] + text[start:]


def for_tests(text, path):
    for name in ELSEWHERE.get(path, []):
        start = text.index(f"    @Test fun `{name}`")
        text = text[:start] + text[close_of(text, text.index("{", start)):]
        text = re.sub(r"^import com\.opdcode\.ui\..*\n", "", text, flags=re.M)
    text = re.sub(r"(?<=fun )`[^`]*`", lambda name: re.sub(r"[,.;:()\[\]/<>]", "", name.group()), text)
    return text.replace("::class.java)", "::class)")


def port(text, path):
    text = synchronized(text, path)
    extra = ["import opd.jvm.*"]
    if "Dispatchers.IO" in text:
        extra.append("import kotlinx.coroutines.IO")
    package = re.search(r"^package .*\n", text, re.M)
    return text[:package.end()] + "\n" + "\n".join(extra) + "\n" + text[package.end():]


def main(name, out):
    source, take, leave, overrides, patches = PORTS[name]
    wanted = {}
    for start in take:
        top = os.path.join(ROOT, source, start)
        files = [top] if os.path.isfile(top) else [os.path.join(d, f) for d, _, fs in os.walk(top) for f in fs if f.endswith(".kt")]
        for file in files:
            path = os.path.relpath(file, os.path.join(ROOT, source))
            if path in leave:
                continue
            text = open(file, encoding="utf-8").read()
            for old, new in patches.get(path, []):
                if text.count(old) != 1:
                    raise SystemExit(f"{path}: a patch no longer fits:\n{old}")
                text = text.replace(old, new)
            wanted[path] = port(for_tests(text, path) if name.endswith("-test") else text, path)
    for path in patches:
        if path not in wanted:
            raise SystemExit(f"{path}: patched but not there")
    if overrides:
        top = os.path.join(ROOT, overrides)
        for folder, _, files in os.walk(top):
            for file in files:
                path = os.path.relpath(os.path.join(folder, file), top)
                wanted[path] = open(os.path.join(folder, file), encoding="utf-8").read()
    # Only what changed is written, so that Gradle compiles nothing twice.
    for folder, _, files in os.walk(out, topdown=False):
        for file in files:
            if os.path.relpath(os.path.join(folder, file), out) not in wanted:
                os.remove(os.path.join(folder, file))
    for path, text in wanted.items():
        file = os.path.join(out, path)
        os.makedirs(os.path.dirname(file), exist_ok=True)
        if not os.path.exists(file) or open(file, encoding="utf-8").read() != text:
            open(file, "w", encoding="utf-8").write(text)


main(*sys.argv[1:])
