package com.flx_apps.digitaldetox.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.buffer
import okio.sink
import okio.source
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Two copies of the preferences beside the data store, for when its file breaks.
 *
 * The data store writes a new file, syncs it and renames it over the old one. That survives a
 * power cut as long as the storage writes out what it is told to sync, and not every phone's does:
 * some mount their data partition with `fsync_mode=nobarrier`, where a sync stops at the flash
 * chip's cache. A cut there can keep a file's new length without its contents, the file reads as
 * zeros, and the app fails on the first setting it loads, on every start.
 *
 * A copy written in that same moment would break the same way, so the two take turns and are
 * written at least [INTERVAL_MS] apart: the one not written last has been on the disk for at least
 * that long. A broken file is replaced with the newer copy that still reads, which loses the
 * changes of the last few minutes, the budget time used in them included.
 */
class PreferencesCopies(directory: File, name: String) {
    private val copies = listOf(1, 2).map { File(directory, "$name.$it.preferences_pb") }

    /** The newest copy that still reads, or empty preferences without one. Blocking. */
    fun restore(): Preferences = runBlocking {
        val newest = newestReadable()
        if (newest == null) {
            Timber.e("No copy of the preferences can be read, starting over")
            return@runBlocking emptyPreferences()
        }
        val (file, preferences) = newest
        Timber.w("Restored the preferences from %s, written %tc", file.name, file.lastModified())
        preferences
    }

    /**
     * Copies what [data] holds for as long as [scope] lives: a change right away when the newest
     * copy is [INTERVAL_MS] old, and once it is otherwise.
     */
    fun follow(data: Flow<Preferences>, scope: CoroutineScope) {
        scope.launch {
            data.conflate()
                .catch { Timber.w(it, "Stopped copying the preferences") }
                .collect { preferences ->
                    val newest = newestReadable()
                    if (preferences == newest?.second) return@collect
                    val ageMs = System.currentTimeMillis() - (newest?.first?.lastModified() ?: 0L)
                    // a clock set back makes the newest copy look younger than it is, so the
                    // wait is capped at one interval
                    delay((INTERVAL_MS - ageMs).coerceIn(0L, INTERVAL_MS))
                    val target = copies.first { it != newest?.first }
                    try {
                        write(target, data.first())
                    } catch (e: IOException) {
                        Timber.w(e, "Could not copy the preferences to %s", target.name)
                    }
                }
        }
    }

    private suspend fun newestReadable(): Pair<File, Preferences>? =
        copies.sortedByDescending { it.lastModified() }
            .firstNotNullOfOrNull { file -> read(file)?.let { file to it } }

    private suspend fun read(file: File): Preferences? {
        // also what is left of a copy that was never written; empty preferences restore nothing
        if (file.length() == 0L) return null
        return try {
            file.source().buffer().use { PreferencesSerializer.readFrom(it) }
        } catch (e: IOException) {
            Timber.w(e, "Could not read %s", file.name)
            null
        }
    }

    /** Through a scratch file, so a copy cut off halfway never reads as a shorter one. */
    private suspend fun write(target: File, preferences: Preferences) {
        val scratch = File(target.path + ".tmp")
        FileOutputStream(scratch).use { stream ->
            val sink = stream.sink().buffer()
            PreferencesSerializer.writeTo(preferences, sink)
            sink.flush()
            stream.fd.sync()
        }
        if (!scratch.renameTo(target)) throw IOException("Could not replace ${target.name}")
    }

    private companion object {
        const val INTERVAL_MS = 5 * 60_000L
    }
}
