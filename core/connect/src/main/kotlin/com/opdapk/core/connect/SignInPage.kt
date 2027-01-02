package com.opdapk.core.connect

import java.net.URLDecoder

/** What the browser sees when it comes back from a sign-in. */
internal object SignInPage {
    /** The query of a request line for [path] that carries [state]; null for any other request. */
    fun read(line: String, path: String, state: String): Map<String, String>? {
        val parts = line.split(' ')
        if (parts.size < 2 || parts[0] != "GET" || parts[1].substringBefore('?') != path) return null
        val query = parts[1].substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate {
            decoded(it.substringBefore('=')) to decoded(it.substringAfter('=', ""))
        }
        return query.takeIf { it["state"] == state }
    }

    private fun decoded(text: String): String = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault("")

    fun answer(asked: Map<String, String>?, appName: String): ByteArray {
        val worked = asked?.containsKey("code") == true
        val (status, title, text) = when {
            asked == null -> Triple("404 Not Found", "Nothing here", "This address only waits for a sign-in.")
            worked -> Triple("200 OK", "You are signed in", "Go back to $appName to carry on. You can close this page.")
            else -> Triple("200 OK", "Not signed in", "Go back to $appName to try again. You can close this page.")
        }
        val body = """
            <!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>$title</title>
            <style>html{color-scheme:light dark;font:18px/1.5 system-ui,sans-serif}body{max-width:26rem;margin:20vh auto 0;padding:0 1.5rem}h1{font-size:1.6rem;margin:0 0 .5rem}</style>
            <h1>$title</h1><p>$text</p></html>
        """.trimIndent().encodeToByteArray()
        val head = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\nConnection: close\r\n\r\n"
        return head.encodeToByteArray() + body
    }
}
