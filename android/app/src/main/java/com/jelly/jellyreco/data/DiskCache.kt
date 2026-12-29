package com.jelly.jellyreco.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.File

/** Things that can always be fetched again, kept so pages show at once. */
class DiskCache(private val folder: File) {
    private fun file(name: String) = File(folder, name.replace(Regex("[^A-Za-z0-9-]"), "_") + ".json")
    suspend fun <T> load(name: String, s: KSerializer<T>): T? = withContext(Dispatchers.IO) { runCatching { AppJson.decodeFromString(s, file(name).readText()) }.getOrNull() }
    /** Everything saved whose name starts with this. */
    suspend fun clear(start: String) = withContext(Dispatchers.IO) { folder.listFiles().orEmpty().filter { it.name.startsWith(file(start).name.removeSuffix(".json")) }.forEach { it.delete() } }
    /** Written whole or not at all. */
    suspend fun <T> save(name: String, s: KSerializer<T>, value: T) = withContext(Dispatchers.IO) {
        // A full disk only means it isn't kept.
        val kept = runCatching { folder.mkdirs(); val f = file(name); val new = File(folder, f.name + ".${System.nanoTime()}"); new.writeText(AppJson.encodeToString(s, value)); new.renameTo(f) }; if (kept.isFailure) android.util.Log.w("JellyReco", "not kept: $name")
    }
}
