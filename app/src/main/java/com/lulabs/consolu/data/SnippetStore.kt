package com.lulabs.consolu.data

import com.lulabs.consolu.core.model.ModelJson
import com.lulabs.consolu.core.model.Snippet
import java.io.File

/**
 * Saved snippets (`snippets.json`, 0.4 lane data04, POWER_CONTRACT §3). Pure JVM; `AppStores.get(ctx).snippets`.
 * Snippets hold no secrets (a `{{password}}` variable is asked for each time and never saved).
 */
class SnippetStore(file: File, notifier: Notifier, private val clock: () -> Long = System::currentTimeMillis) :
    JsonListStore<Snippet>(file, notifier, ModelJson::encodeSnippets, ModelJson::decodeSnippets, { it.id }) {

    companion object {
        /** Most recently used first (never-used last), then name. */
        val BY_RECENT: Comparator<Snippet> = compareByDescending<Snippet> { it.lastUsedAt ?: Long.MIN_VALUE }
            .thenBy { it.name.lowercase() }.thenBy { it.id }
    }

    /**
     * The picker's list for [hostId]: snippets made for this host first, then global ones, each group by lastUsedAt
     * (desc). [hostId] null (no host context) = global snippets only.
     */
    fun forHost(hostId: String?): List<Snippet> {
        val list = all()
        val own = if (hostId == null) emptyList() else list.filter { it.hostIds.isNotEmpty() && hostId in it.hostIds }.sortedWith(BY_RECENT)
        val global = list.filter { it.hostIds.isEmpty() }.sortedWith(BY_RECENT)
        return own + global
    }

    /**
     * Saves [s] (stamps updatedAt, and createdAt for new ones; trims the name; drops duplicate host ids). Throws
     * IllegalArgumentException when [Snippet.validate] finds a problem (the editor checks first). Returns the stored copy.
     */
    fun save(s: Snippet): Snippet {
        val clean = s.copy(name = s.name.trim(), hostIds = s.hostIds.distinct())
        val problems = clean.validate()
        require(problems.isEmpty()) { "snippet not valid: $problems" }
        val now = clock()
        val prev = get(clean.id)
        val stored = clean.copy(
            createdAt = if (clean.createdAt == 0L) (prev?.createdAt?.takeIf { it != 0L } ?: now) else clean.createdAt,
            updatedAt = now,
        )
        upsert(stored)
        return stored
    }

    fun delete(id: String): Boolean = remove(id)

    /** After Insert / Run: lastUsedAt = now, useCount + 1. Unknown id = no-op. */
    fun markUsed(id: String) {
        val now = clock()
        mutate { list ->
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) false else { list[i] = list[i].copy(lastUsedAt = now, useCount = list[i].useCount + 1); true }
        }
    }

    /** A copy named "<name> (copy)" (Duplicate in the Snippets tab), saved; usage counters reset. */
    fun duplicate(id: String, copySuffix: String = " (copy)"): Snippet? {
        val s = get(id) ?: return null
        val name = (s.name + copySuffix).take(Snippet.MAX_NAME_CHARS)
        return save(s.copy(id = newId(), name = name, createdAt = 0L, lastUsedAt = null, useCount = 0))
    }

    /**
     * When host [hostId] is deleted: drops it from every snippet's host list. A snippet that was ONLY for that host is
     * kept and becomes global (nothing the user typed is lost). Returns how many snippets changed.
     */
    fun dropHost(hostId: String): Int {
        var n = 0
        val now = clock()
        mutate { list ->
            for (i in list.indices) {
                val s = list[i]
                if (hostId in s.hostIds) { list[i] = s.copy(hostIds = s.hostIds.filter { it != hostId }, updatedAt = now); n++ }
            }
            n > 0
        }
        return n
    }
}
