package io.github.pean.loft

import kotlinx.coroutines.flow.MutableStateFlow

/** What happened to a conversation in a Flyover. */
enum class Outcome { ARCHIVED, DELETED, MOVED, SNOOZED, SKIPPED, OTHER }

/** The outcomes that take a conversation out of the inbox. */
private val GONE = setOf(Outcome.ARCHIVED, Outcome.DELETED, Outcome.MOVED, Outcome.SNOOZED)

/**
 * A Flyover: the conversations that were in the inbox when it started, top to bottom, and how far it has come.
 * Mail that arrives meanwhile is not part of it.
 */
data class FlyoverRun(
    val rows: List<ThreadRow>,
    val at: Int = 0,
    val results: Map<String, Outcome> = emptyMap(),
) {
    val current: ThreadRow?
        get() = rows.getOrNull(at)

    val finished: Boolean
        get() = at >= rows.size

    /** Where it is, like "12 of 87". */
    val place: String
        get() = "${minOf(at + 1, rows.size)} of ${rows.size}"

    /**
     * The current conversation is done with [outcome]: on to the next. With [key], only if that is still the current
     * one, so that a late answer about an earlier conversation doesn't skip this one.
     */
    fun after(outcome: Outcome, key: String? = null): FlyoverRun {
        val row = current?.takeIf { key == null || it.key == key } ?: return this
        return copy(at = at + 1, results = results + (row.key to outcome))
    }

    /** Undo took [keys] back: the Flyover returns to the first of them that it had passed. */
    fun undone(keys: Set<String>): FlyoverRun {
        val back = rows.indices.firstOrNull { rows[it].key in keys && rows[it].key in results } ?: return this
        return copy(at = back, results = results - keys)
    }

    /** The nearest conversation before this one that is still in the inbox: skipped or left as it was, not archived, deleted or moved. */
    val previousAt: Int?
        get() = (at - 1 downTo 0).firstOrNull { results[rows[it].key] !in GONE }

    /** Back to it, which counts as not done again. The ones archived, deleted or moved on the way stay so. */
    fun previous(): FlyoverRun {
        val back = previousAt ?: return this
        return copy(at = back, results = results - rows[back].key)
    }

    fun count(outcome: Outcome) = results.values.count { it == outcome }

    /** What the end screen says, like "Archived 5, deleted 2, skipped 1". */
    fun summary(): String {
        val parts = listOf(Outcome.ARCHIVED to "archived", Outcome.DELETED to "deleted", Outcome.MOVED to "moved", Outcome.SNOOZED to "snoozed", Outcome.SKIPPED to "skipped")
            .mapNotNull { (o, word) -> count(o).takeIf { it > 0 }?.let { "$word $it" } }
        return if (parts.isEmpty()) "Nothing to go through" else parts.joinToString(", ").replaceFirstChar { it.uppercase() }
    }
}

/** Goes through the inbox one conversation at a time, showing each in the reader. */
class Flyover(private val conversations: Conversations) {
    val run = MutableStateFlow<FlyoverRun?>(null)

    fun start(rows: List<ThreadRow>) {
        run.value = FlyoverRun(rows)
        show()
    }

    /** The conversation on screen is done: shows the next, or the end. See [FlyoverRun.after] for [key]. */
    fun done(outcome: Outcome, key: String? = null) {
        val r = run.value ?: return
        val next = r.after(outcome, key)
        if (next == r) return
        run.value = next
        show()
    }

    fun skip() = done(Outcome.SKIPPED)

    fun previous() {
        val r = run.value ?: return
        val back = r.previous()
        if (back == r) return
        run.value = back
        show()
    }

    /** Undo took these conversations back. */
    fun undone(keys: Set<String>) {
        val r = run.value ?: return
        val back = r.undone(keys)
        if (back == r) return
        run.value = back
        show()
    }

    /** Back, or the end screen's button: leaves for the list. */
    fun leave() {
        run.value = null
        conversations.close()
    }

    private fun show() {
        val row = run.value?.current
        if (row != null) conversations.open(row) else conversations.close()
    }
}
