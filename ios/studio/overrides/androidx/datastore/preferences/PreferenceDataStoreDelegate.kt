package androidx.datastore.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File
import kotlin.properties.ReadOnlyProperty
import okio.Path.Companion.toPath

/** One store for each file, which is made when it is first asked for. */
fun preferencesDataStore(name: String): ReadOnlyProperty<Context, DataStore<Preferences>> {
    var store: DataStore<Preferences>? = null
    return ReadOnlyProperty { context, _ ->
        opd.jvm.synchronized(Unit) {
            store ?: PreferenceDataStoreFactory.createWithPath {
                val folder = File(context.filesDir, "datastore").also { it.mkdirs() }
                File(folder, "$name.preferences_pb").path.toPath()
            }.also { store = it }
        }
    }
}
