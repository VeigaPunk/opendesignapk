#!/usr/bin/env python3
"""Copies the Android sources of an app to build/ported/NAME, changed as far as Kotlin for iPhone needs it.

Usage: port.py NAME OUT. The apps are described below; files under OVERRIDES take the place of the
Android file with the same path. A patch that no longer fits its file stops the build."""
import os, re, shutil, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
CODER = "coder/src/main/kotlin/com/opdcode"

# name: (source folder, [paths to take], [paths to leave], overrides folder, patches)
# patches: {path: [(old, new) or (start, end, new)]}; the second replaces from start up to end, and "" is the end of the file.
PORTS = {
    "code-core": ("coder/src/main/kotlin", ["com/opdcode/engine", "com/opdcode/data"], ["com/opdcode/data/Covers.kt", "com/opdcode/data/SecretCipher.kt"], "ios/code-core/overrides", {
        "com/opdcode/engine/preview/Runner.kt": [("Runner::class.java.getResourceAsStream(\"/opdrun/$name\")", "opd.jvm.resource(\"opdrun/$name\")")],
        # The compiler trusts a null check less when the class comes from another module.
        "com/opdcode/engine/preview/PreviewServer.kt": [
            ("!HostRule.isPrivateHost(target.host)", "!HostRule.isPrivateHost(target.host.orEmpty())"),
            ("val origin = \"https://$host\"", "val origin = \"$pageScheme://$host\""), ("it.scheme == \"https\" && it.host == host", "it.scheme == pageScheme && it.host == host"),
        ],
        "com/opdcode/data/UsageLedger.kt": [("LocalDate::now", "LocalDate.Companion::now")],
    }),
    "code-core-test": ("coder/src/test/kotlin", ["com/opdcode/engine", "com/opdcode/data"], [], None, {
        "com/opdcode/data/KeyRingTest.kt": [("AesGcm(KeyGenerator.getInstance(\"AES\").apply { init(256) }.generateKey())", "SealingCipher(SealingCipher.newKey())"), ("import javax.crypto.KeyGenerator\n", ""), ("(bytes.last() + 1).toByte()", "(bytes[bytes.size - 1] + 1).toByte()")],
    }),
    "model": ("core/model/src/main/kotlin", ["com/opdapk/core/model"], [], None, {}),
    "design": ("core/designsystem/src/main/kotlin", ["com/opdapk/core/designsystem"], ["com/opdapk/core/designsystem/components/AssetThumbnail.kt"], "ios/design/overrides", {
        "com/opdapk/core/designsystem/theme/Type.kt": [("import androidx.compose.ui.text.font.Font\n", "import opd.phone.Font\n")],
        "com/opdapk/core/designsystem/components/SchemaForm.kt": [("import androidx.compose.material3.ExposedDropdownMenuBox\n", "import androidx.compose.material3.ExposedDropdownMenu\nimport androidx.compose.material3.ExposedDropdownMenuBox\n")],
        # The colours of the wallpaper are Android's own.
        "com/opdapk/core/designsystem/theme/Theme.kt": [
            ("        dynamicColor && Build", "        darkTheme ->", ""), ("import androidx.compose.material3.dynamicDarkColorScheme\nimport androidx.compose.material3.dynamicLightColorScheme\n", ""),
        ],
    }),
    # What needs Android itself is in the port called "studio".
    "network": ("core/network/src/main/kotlin", ["com/opdapk/core/network"], [], None, {
        "com/opdapk/core/network/GatewayClient.kt": [("override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()", "override val acceptedIssuers: Array<X509Certificate> = emptyArray()")],
        "com/opdapk/core/network/GatewayEndpoint.kt": [("require(uri.scheme.equals(", "require(uri.scheme.orEmpty().equals("), ("${uri.scheme.lowercase()}://${uri.host}:", "${uri.scheme.orEmpty().lowercase()}://${uri.host}:"), ("${uri.scheme.lowercase()}://${uri.host}\"", "${uri.scheme.orEmpty().lowercase()}://${uri.host}\"")],
        "com/opdapk/core/network/cloud/CloudJobRunner.kt": [("Instant.parse(record.job.createdAt)", "Instant.parse(record.job.createdAt.orEmpty())")],
        "com/opdapk/core/network/UploadSource.kt": [("import android.content.Context\nimport android.net.Uri\nimport android.provider.OpenableColumns\n", ""), ("/**\n * A `content://`", "", "")],
        "com/opdapk/core/network/cloud/MediaInspector.kt": [("import android.graphics.Bitmap\nimport android.graphics.BitmapFactory\nimport android.media.MediaMetadataRetriever\n", ""), ("/** [MediaInspector] over", "", "")],
    }),
    "data": ("core/data/src/main/kotlin", ["com/opdapk/core/data"], ["com/opdapk/core/data/AppGraph.kt", "com/opdapk/core/data/settings"], None, {
        "com/opdapk/core/data/token/TokenCipher.kt": [
            ("import android.security.keystore.KeyGenParameterSpec", "/**\n * Seals the per-device", ""), ("/**\n * AES-256-GCM with a caller", "", "/** Seals with a [master] key, which the app keeps in the iPhone's Keychain. */\nclass SealingTokenCipher(master: ByteArray) : TokenCipher {\n    private val sealer = Sealer(master, \"opdapk\")\n    override fun encrypt(plain: String): String = sealer.seal(plain)\n    override fun decrypt(sealed: String): String? = sealer.open(sealed)\n}\n"),
        ],
        "com/opdapk/core/data/pairing/PairingStore.kt": [
            ("import android.content.Context\n", ""), ("import androidx.datastore.preferences.preferencesDataStore\n", ""),
            ("/** The one DataStore handle", "/**\n * [PairingStore] over", ""), ("class DataStorePairingStore internal constructor(", "class DataStorePairingStore("),
            ("    constructor(context: Context", "    /** The last known rows", ""),
        ],
    }),
    "model-test": ("core/model/src/test/kotlin", ["com"], [], None, {}),
    # Left out: a test that starts a program.
    "network-test": ("core/network/src/test/kotlin", ["com"], ["com/opdapk/core/network/cloud/MockCloudScriptTest.kt"], None, {
        "com/opdapk/core/network/GatewayClientTest.kt": [
            # The test server here speaks no TLS; the tests of the app itself pair with one that does.
            ("    @Test\n    fun pinnedCertificateIsTheIdentity", "    @Test\n    fun redirectIsNeverFollowed", ""),
            ("import okhttp3.tls.HandshakeCertificates\nimport okhttp3.tls.HeldCertificate\n", ""),
        ],
        "com/opdapk/core/network/OdRunEventsTest.kt": [("javaClass.getResource(\"/od-run-events.json\")", "opd.jvm.resource(\"core/network/src/test/resources/od-run-events.json\")"), ("resource.readText()", "resource.bufferedReader().readText()"), ("findAll(servedBody.get())", "findAll(servedBody.get().orEmpty())")],
        "com/opdapk/core/network/cloud/CloudTestSupport.kt": [("CloudGateway::class.java.classLoader!!.getResource(\"catalog.json\")).readText()", "opd.jvm.resource(\"research/cloud-fixtures/catalog.json\")).bufferedReader().readText()")],
        "com/opdapk/core/network/cloud/CloudGatewayTest.kt": [
            ("        val root = Logger", "        val errors = ArrayList", ""), ("            root.removeHandler(handler)\n", ""),
            ("import java.util.logging.Handler\n", ""), ("import java.util.logging.Level\n", ""), ("import java.util.logging.LogRecord\n", ""), ("import java.util.logging.Logger\n", ""),
            ("import java.io.PrintWriter\nimport java.io.StringWriter\n", ""), ("StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()", "e.stackTraceToString()"),
        ],
    }),
    "data-test": ("core/data/src/test/kotlin", ["com"], ["com/opdapk/core/data/token/AesGcmTest.kt"], None, {
        "com/opdapk/core/data/pairing/DataStorePairingStoreTest.kt": [
            ("import com.opdapk.core.data.token.AesGcm\n", "import com.opdapk.core.data.token.SealingTokenCipher\n"), ("import javax.crypto.KeyGenerator\n", ""),
            ("cipher = AesGcm(KeyGenerator.getInstance(\"AES\").apply { init(256) }.generateKey())", "cipher = SealingTokenCipher(Sealer.newKey())"),
            ("foreign = AesGcm(KeyGenerator.getInstance(\"AES\").apply { init(256) }.generateKey())", "foreign = SealingTokenCipher(Sealer.newKey())"),
            ("PreferenceDataStoreFactory.create(migrations = migrations, scope = CoroutineScope(Dispatchers.IO + job)) { file }", "PreferenceDataStoreFactory.createWithPath(migrations = migrations, scope = CoroutineScope(Dispatchers.IO + job)) { file.path.toPath() }"),
            ("import kotlinx.coroutines.runBlocking\n", "import kotlinx.coroutines.runBlocking\nimport okio.Path.Companion.toPath\n"),
        ],
    }),
    "code": ("coder/src/main/kotlin", ["com/opdcode"], [
        "com/opdcode/engine", "com/opdcode/data/JsonFile.kt", "com/opdcode/data/KeyRing.kt", "com/opdcode/data/ModelLibrary.kt", "com/opdcode/data/ProjectStore.kt",
        "com/opdcode/data/SecretCipher.kt", "com/opdcode/data/SettingsStore.kt", "com/opdcode/data/UsageBoard.kt", "com/opdcode/data/UsageLedger.kt",
        "com/opdcode/MainActivity.kt", "com/opdcode/CoderApplication.kt", "com/opdcode/run/BuildService.kt", "com/opdcode/run/Notices.kt", "com/opdcode/run/RunManager.kt",
        "com/opdcode/ui/workspace/Sharing.kt", "com/opdcode/licenses/Licenses.kt",
    ], "ios/code/overrides", {
        "com/opdcode/run/ProjectWebView.kt": [
            # WKWebView has none of these doors; see android.webkit.WebView in ios/phone.
            ("/**\n * The settings every WebView", "/** Answers a page's requests", "/** Nothing to close: see [WebView]. */\nfun secure(@Suppress(\"UNUSED_PARAMETER\") web: WebView) = Unit\n\n"),
            ("import android.view.ViewGroup\n", ""), ("import android.webkit.CookieManager\n", ""), ("import android.webkit.ServiceWorkerClient\nimport android.webkit.ServiceWorkerController\n", ""),
            ("import android.webkit.WebSettings\n", ""), ("import com.opdcode.BuildConfig\n", ""),
        ],
        "com/opdcode/run/WebViewChecker.kt": [("            val density = context", "            web.loadUrl(server.url(path))", "            web.hide(width.dp, HEIGHT_DP)\n"), ("decode(file.at(\"base64\").text)", "decode(file.at(\"base64\").text.orEmpty())"),
            ("            crashed = false\n            web.loadUrl(", "            crashed = false\n            web.hide(360, HEIGHT_DP)\n            web.loadUrl(")],
        "com/opdcode/run/ProjectSession.kt": [("Android paused this", "The iPhone paused this"),
            ("Background work has a daily time limit. Everything so far is saved; continue while the app is open.", "An app gets about half a minute after you leave it. Everything so far is saved; keep the app open while it works.")],
        "com/opdcode/ui/common/Common.kt": [("    return try {\n        context.startActivity", "/** 128000", "    return opd.phone.openUrl(url)\n}\n\n"),
            ("import android.content.ActivityNotFoundException\n", ""), ("import android.content.Intent\n", "")],
        "com/opdcode/licenses/LicensesScreen.kt": [(".bufferedReader().use { it.readText() }", ".use { it.readBytes().decodeToString() }")],
        "com/opdcode/ui/usage/UsageViews.kt": [("state.usage.report.facts.first()", "state.usage.report!!.facts.first()")],
        "com/opdcode/ui/keys/KeyImport.kt": [("/** The text on the clipboard.", "/** Checks every key", "/** The text on the clipboard. iOS asks the person first. */\ninternal fun clipboardText(@Suppress(\"UNUSED_PARAMETER\") context: Context): String = opd.phone.clipboardText()\n\n"),
            ("import android.content.ClipboardManager\n", "")],
        "com/opdcode/ui/workspace/Composer.kt": [("private fun smallJpeg(", "/** Asks once", "private fun smallJpeg(@Suppress(\"UNUSED_PARAMETER\") context: Context, uri: Uri): ByteArray? = opd.phone.smallJpeg(uri, LONGEST_SIDE)\n\n"),
            ("import android.graphics.ImageDecoder\n", "")],
        "com/opdcode/ui/projects/HomeScreen.kt": [("private fun fileName(", "", "private fun fileName(@Suppress(\"UNUSED_PARAMETER\") context: android.content.Context, uri: Uri): String =\n    uri.lastPathSegment?.substringBeforeLast('.')?.ifBlank { null } ?: \"Imported project\"\n")],
        "com/opdcode/ui/workspace/WorkspaceScreen.kt": [("    val save = rememberLauncherForActivityResult", "    return sharing", "")],
        "com/opdcode/ui/workspace/PreviewPane.kt": [
            ("        val scale = PICTURE_WIDTH / web.width.toFloat()", "    }\n\n    private fun isFlat", "        web.picture(PICTURE_WIDTH) { picture -> if (!picture.isFlat()) onPicture(picture) }\n"),
            ("    private fun isFlat(", "    private fun create()", ""),
            ("import android.graphics.Canvas\n", ""),
            # Compose moves a view of the system but does not shrink it.
            ("        AndroidView(\n", "        if (!controller.drawn)", "        androidx.compose.ui.viewinterop.ScaledView({ controller.view() }, pageWidth.value, Modifier.fillMaxSize())\n"),
            ("import androidx.compose.ui.viewinterop.AndroidView\n", ""),
        ],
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
            if any(path == out_ or path.startswith(out_ + "/") for out_ in leave):
                continue
            text = open(file, encoding="utf-8").read()
            for old, *end, new in patches.get(path, []):
                if text.count(old) != 1 or (end and end[0] not in text[text.index(old):]):
                    raise SystemExit(f"{path}: a patch no longer fits:\n{old}")
                if end:
                    start = text.index(old)
                    text = text[:start] + new + (text[text.index(end[0], start):] if end[0] else "")
                else:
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
