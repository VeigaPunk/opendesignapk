package com.opdapk.core.network.cloud

import com.opdapk.core.model.AssetKind
import java.io.File

/** What a finished file is, read from its first bytes rather than from what the server called it. */
internal class MediaType(val mime: String, val suffix: String) {
    val kind: AssetKind
        get() = when (mime.substringBefore('/')) {
            "image" -> AssetKind.IMAGE
            "video" -> AssetKind.VIDEO
            "audio" -> AssetKind.AUDIO
            else -> AssetKind.OTHER
        }
}

internal object MediaTypes {

    private val BY_SUFFIX = listOf(
        MediaType("image/png", ".png"),
        MediaType("image/jpeg", ".jpg"),
        MediaType("image/webp", ".webp"),
        MediaType("image/gif", ".gif"),
        MediaType("video/mp4", ".mp4"),
        MediaType("video/quicktime", ".mov"),
        MediaType("video/webm", ".webm"),
        MediaType("audio/mpeg", ".mp3"),
        MediaType("audio/wav", ".wav"),
        MediaType("audio/ogg", ".ogg"),
        MediaType("audio/mp4", ".m4a"),
        MediaType("audio/pcm", ".pcm"),
    ).associateBy { it.suffix }

    fun ofSuffix(suffix: String?): MediaType? = BY_SUFFIX[suffix]

    fun ofMime(mime: String?): MediaType? = BY_SUFFIX.values.firstOrNull { it.mime == mime }

    fun sniff(file: File): MediaType? {
        val head = ByteArray(16)
        val read = file.inputStream().use { it.readNBytesCompat(head) }
        fun at(offset: Int, text: String) =
            read >= offset + text.length && text.indices.all { head[offset + it] == text[it].code.toByte() }
        fun byte(index: Int) = if (index < read) head[index].toInt() and 0xFF else -1
        val suffix = when {
            byte(0) == 0x89 && at(1, "PNG") -> ".png"
            byte(0) == 0xFF && byte(1) == 0xD8 && byte(2) == 0xFF -> ".jpg"
            at(0, "GIF8") -> ".gif"
            at(0, "RIFF") && at(8, "WEBP") -> ".webp"
            at(0, "RIFF") && at(8, "WAVE") -> ".wav"
            at(4, "ftypqt") -> ".mov"
            at(4, "ftypM4A") -> ".m4a"
            at(4, "ftyp") -> ".mp4"
            byte(0) == 0x1A && byte(1) == 0x45 && byte(2) == 0xDF && byte(3) == 0xA3 -> ".webm"
            at(0, "OggS") -> ".ogg"
            at(0, "ID3") || (byte(0) == 0xFF && byte(1) and 0xE6 == 0xE2) -> ".mp3"
            else -> null
        }
        return ofSuffix(suffix)
    }

    /** `readNBytes` only exists from Android 13 on. */
    private fun java.io.InputStream.readNBytesCompat(into: ByteArray): Int {
        var filled = 0
        while (filled < into.size) {
            val count = read(into, filled, into.size - filled)
            if (count < 0) break
            filled += count
        }
        return filled
    }
}
