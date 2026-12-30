package com.opdcode.data

import com.opdcode.engine.net.AppJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException

/**
 * One value in one JSON file. A write lands completely or not at all, and a file that cannot be read is
 * set aside instead of being overwritten.
 */
class JsonFile<T>(private val file: File, private val serializer: KSerializer<T>, private val empty: () -> T) {

    @Synchronized
    fun read(): T {
        if (!file.isFile) return empty()
        return try {
            AppJson.decodeFromString(serializer, file.readText())
        } catch (e: SerializationException) {
            setAside()
        } catch (e: IllegalArgumentException) {
            setAside()
        } catch (e: IOException) {
            // A failed read is not a damaged file: leave it alone and use the default.
            empty()
        }
    }

    @Synchronized
    fun write(value: T) {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".part")
        FileOutputStream(temp).use { out ->
            out.write(AppJson.encodeToString(serializer, value).toByteArray())
            out.fd.sync()
        }
        if (!temp.renameTo(file)) throw IOException("${file.name} could not be saved")
    }

    private fun setAside(): T {
        file.renameTo(File(file.path + ".unreadable"))
        return empty()
    }
}
