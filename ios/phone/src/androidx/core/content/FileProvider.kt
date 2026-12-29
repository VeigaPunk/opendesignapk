package androidx.core.content

import android.content.Context
import android.net.Uri
import java.io.File
import opd.phone.toUri
import opd.phone.toUrl

object FileProvider {
    fun getUriForFile(@Suppress("UNUSED_PARAMETER") context: Context, @Suppress("UNUSED_PARAMETER") authority: String, file: File): Uri = file.toUrl().toUri()
}
