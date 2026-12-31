package com.opdapk.core.connect

import com.opdapk.core.model.OpdJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer

/** Encrypts what must not lie around readable; each app brings the key it already keeps for that. */
interface Sealer {
    fun seal(plain: String): String

    /** Null when the key is gone or the text was changed. */
    fun open(sealed: String): String?
}

/** One value in one file that is encrypted as a whole. A write lands completely or not at all. */
internal class SealedJson<T : Any>(private val file: File, private val sealer: Sealer, private val serializer: KSerializer<T>, private val empty: () -> T) {
    private val lock = Mutex()
    private val states = MutableStateFlow<T?>(null)

    /** Null until the file has been read once. */
    val state: StateFlow<T?> = states.asStateFlow()

    suspend fun load(): T = states.value ?: lock.withLock { read() }

    suspend fun change(edit: (T) -> T) = lock.withLock {
        val next = edit(read())
        withContext(Dispatchers.IO) { write(next) }
        states.value = next
    }

    private suspend fun read(): T = states.value ?: withContext(Dispatchers.IO) {
        val sealed = if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        // A phone that lost its key, after a move to another one, starts empty.
        sealed?.let(sealer::open)?.let { runCatching { OpdJson.decodeFromString(serializer, it) }.getOrNull() } ?: empty()
    }.also { states.value = it }

    private fun write(value: T) {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".part")
        FileOutputStream(temp).use { out ->
            out.write(sealer.seal(OpdJson.encodeToString(serializer, value)).encodeToByteArray())
            out.fd.sync()
        }
        if (!temp.renameTo(file)) throw IOException("${file.name} could not be saved")
    }
}
