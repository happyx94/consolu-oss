package com.lulabs.consolu.data

import com.lulabs.consolu.core.model.ModelJson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shared plumbing for Consolu's app-private JSON stores (pure JVM: java.io/nio only, so the stores are unit-tested
 * on the JVM; the Android wiring is in [AppStores]). Lane app-core.
 */

/** Called (via the store's notifier — the main thread on Android) after the store's contents changed. */
fun interface StoreListener {
    fun onStoreChanged()
}

/** Runs listener callbacks. Android: `Handler(Looper.getMainLooper())::post`; tests: `Runnable::run`. */
fun interface Notifier {
    fun post(r: Runnable)

    companion object {
        val DIRECT = Notifier { it.run() }
    }
}

/** A store whose file has a NEWER schema than this build: reads work, writes throw (never clobber newer data). */
class StoreReadOnlyException(message: String) : IllegalStateException(message)

object AtomicFiles {
    /** Write via `<name>.tmp` + fsync + atomic rename (a crash leaves either the old or the new file, never half). */
    fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun writeText(file: File, text: String) = write(file, text.toByteArray(Charsets.UTF_8))

    /** null when the file doesn't exist. A leftover `.tmp` from a crash is ignored (and removed). */
    fun readText(file: File): String? {
        File(file.parentFile, file.name + ".tmp").let { if (it.exists()) it.delete() }
        return if (file.exists()) file.readText(Charsets.UTF_8) else null
    }
}

fun newId(): String = UUID.randomUUID().toString()

/**
 * A list of items with string ids persisted as one JSON document. Loads lazily on first access; every mutation
 * writes the whole file atomically (files are small: hosts/keys/identities/known hosts) and then notifies listeners.
 * Thread-safe (one lock per store). A corrupt file is moved aside to `<name>.corrupt-<millis>` and the store starts
 * empty ([lastLoadProblem] says so for the UI); a newer-schema file makes the store read-only.
 */
abstract class JsonListStore<T : Any>(
    val file: File,
    private val notifier: Notifier,
    private val encode: (List<T>) -> String,
    private val decode: (String) -> List<T>,
    private val idOf: (T) -> String,
) {
    private val lock = Any()
    private var items: MutableList<T>? = null
    private val listeners = CopyOnWriteArrayList<StoreListener>()

    @Volatile var readOnlyReason: String? = null
        private set

    @Volatile var lastLoadProblem: String? = null
        private set

    protected fun <R> locked(block: (MutableList<T>) -> R): R = synchronized(lock) { block(ensureLoaded()) }

    private fun ensureLoaded(): MutableList<T> {
        items?.let { return it }
        val text = AtomicFiles.readText(file)
        val loaded: MutableList<T> = if (text == null) ArrayList() else try {
            ArrayList(decode(text))
        } catch (e: ModelJson.NewerSchemaException) {
            readOnlyReason = e.message
            lastLoadProblem = e.message
            ArrayList()
        } catch (e: Exception) {
            val aside = File(file.parentFile, file.name + ".corrupt-" + System.currentTimeMillis())
            file.renameTo(aside)
            lastLoadProblem = "${file.name} couldn't be read (${e.javaClass.simpleName}: ${e.message}); kept as ${aside.name}"
            ArrayList()
        }
        items = loaded
        return loaded
    }

    fun all(): List<T> = locked { ArrayList(it) }

    fun get(id: String): T? = locked { list -> list.firstOrNull { idOf(it) == id } }

    /** Insert or replace by id (keeps the item's position when replacing). */
    open fun upsert(item: T) = mutate { list ->
        val i = list.indexOfFirst { idOf(it) == idOf(item) }
        if (i >= 0) list[i] = item else list.add(item)
        true
    }

    /** 0.4: [upsert] for several items with one file write (import / restore). */
    fun upsertAll(newItems: List<T>): Boolean {
        if (newItems.isEmpty()) return false
        return mutate { list ->
            val index = HashMap<String, Int>()
            list.forEachIndexed { i, it -> index[idOf(it)] = i }
            for (item in newItems) {
                val i = index[idOf(item)]
                if (i != null) list[i] = item else { index[idOf(item)] = list.size; list.add(item) }
            }
            true
        }
    }

    fun remove(id: String): Boolean = mutate { list -> list.removeAll { idOf(it) == id } }

    fun replaceAll(newItems: List<T>) = mutate { list ->
        list.clear()
        list.addAll(newItems)
        true
    }

    /** [block] returns true when it changed something; then the file is written and listeners run. */
    protected fun mutate(block: (MutableList<T>) -> Boolean): Boolean {
        val changed = synchronized(lock) {
            val list = ensureLoaded()
            readOnlyReason?.let { throw StoreReadOnlyException(it) }
            val snapshot = ArrayList(list)
            val c = block(list)
            if (c) {
                try {
                    AtomicFiles.writeText(file, encode(list))
                } catch (e: Exception) {
                    list.clear()
                    list.addAll(snapshot)
                    throw e
                }
            }
            c
        }
        if (changed) fire()
        return changed
    }

    fun addListener(l: StoreListener) { listeners.addIfAbsent(l) }
    fun removeListener(l: StoreListener) { listeners.remove(l) }

    protected fun fire() {
        if (listeners.isEmpty()) return
        notifier.post(Runnable { for (l in listeners) l.onStoreChanged() })
    }
}
