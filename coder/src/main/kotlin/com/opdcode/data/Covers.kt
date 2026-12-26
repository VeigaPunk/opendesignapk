package com.opdcode.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The small pictures of templates and projects, read once and kept while there is room. */
class Covers(private val openTemplate: (String) -> InputStream, private val projects: ProjectStore) {
    private val kept = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    /** What is already in memory, so a screen that comes back does not flash. */
    fun keptTemplate(id: String): ImageBitmap? = kept.get("template-$id")?.asImageBitmap()
    fun keptProject(project: Project): ImageBitmap? = project.cover?.let { kept.get("${project.id}-$it") }?.asImageBitmap()

    suspend fun template(id: String): ImageBitmap? = load("template-$id") { openTemplate(id) }

    suspend fun project(project: Project): ImageBitmap? {
        val taken = project.cover ?: return null
        return load("${project.id}-$taken") { projects.folder(project.id).cover.inputStream() }
    }

    private suspend fun load(key: String, open: () -> InputStream): ImageBitmap? = withContext(Dispatchers.IO) {
        val bitmap = kept.get(key) ?: try {
            open().use(BitmapFactory::decodeStream)?.also { kept.put(key, it) }
        } catch (e: IOException) {
            null
        }
        bitmap?.asImageBitmap()
    }
}
