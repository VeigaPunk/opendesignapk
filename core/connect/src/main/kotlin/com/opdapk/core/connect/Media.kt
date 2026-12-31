package com.opdapk.core.connect

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink

/** A finished file on this phone and what is known about it. */
class Media(
    val file: File,
    val name: String,
    val mime: String,
    val width: Int? = null,
    val height: Int? = null,
    val seconds: Double? = null,
    /** For a file that is not on this phone yet. */
    private val expected: Long? = null,
) {
    val size: Long get() = expected ?: file.length()
}

/** [length] bytes of [file] from [offset] on, streamed. [progress] hears how many bytes of the file are out. */
internal class PartOfFile(
    private val file: File,
    private val type: String,
    private val offset: Long = 0,
    private val length: Long = file.length() - offset,
    private val progress: (Long) -> Unit = {},
) : RequestBody() {
    override fun contentType(): MediaType? = type.toMediaTypeOrNull()

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        FileInputStream(file).use { input ->
            input.skipExactly(offset)
            val buffer = ByteArray(BLOCK)
            var left = length
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (count < 0) throw IOException("the file became shorter while it was sent")
                sink.write(buffer, 0, count)
                left -= count
                progress(offset + length - left)
            }
        }
    }

    private companion object {
        const val BLOCK = 64 * 1024
    }
}

private fun FileInputStream.skipExactly(count: Long) {
    var left = count
    while (left > 0) {
        val moved = skip(left)
        if (moved <= 0) throw IOException("the file is shorter than expected")
        left -= moved
    }
}
