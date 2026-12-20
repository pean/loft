package io.github.pean.loft

/** What triage can do to a conversation. Each has an inverse, which is what Undo sends. */
enum class Kind {
    ARCHIVE, UNARCHIVE, TRASH, UNTRASH, STAR, UNSTAR, UNREAD, READ, MOVE, UNMOVE;

    fun inverse(): Kind =
        when (this) {
            ARCHIVE -> UNARCHIVE
            UNARCHIVE -> ARCHIVE
            TRASH -> UNTRASH
            UNTRASH -> TRASH
            STAR -> UNSTAR
            UNSTAR -> STAR
            UNREAD -> READ
            READ -> UNREAD
            MOVE -> UNMOVE
            UNMOVE -> MOVE
        }

    /** The labels Gmail adds and removes for this action; [arg] is the label a move is to or from. */
    fun change(arg: String): LabelChange =
        when (this) {
            ARCHIVE -> LabelChange(remove = listOf("INBOX"))
            UNARCHIVE, UNTRASH -> LabelChange(add = listOf("INBOX"))
            TRASH -> LabelChange(add = listOf("TRASH"), remove = listOf("INBOX"))
            STAR -> LabelChange(add = listOf("STARRED"))
            UNSTAR -> LabelChange(remove = listOf("STARRED"))
            UNREAD -> LabelChange(add = listOf("UNREAD"))
            READ -> LabelChange(remove = listOf("UNREAD"))
            MOVE -> LabelChange(add = listOf(arg), remove = listOf("INBOX"))
            UNMOVE -> LabelChange(add = listOf("INBOX"), remove = listOf(arg))
        }

    /** The inbox row after this action, or null when the conversation leaves the inbox. */
    fun applyTo(row: ThreadRow): ThreadRow? =
        when (this) {
            ARCHIVE, TRASH, MOVE -> null
            STAR -> row.copy(starred = true)
            UNSTAR -> row.copy(starred = false)
            UNREAD -> row.copy(unread = true)
            READ -> row.copy(unread = false)
            UNARCHIVE, UNTRASH, UNMOVE -> row
        }
}

data class LabelChange(val add: List<String> = emptyList(), val remove: List<String> = emptyList())

data class Label(val id: String, val name: String)

/**
 * Somewhere other than the inbox to read: Archive, Trash or one of the account's labels. Conversations in it
 * can go back to the inbox, and nothing else.
 */
data class Folder(val name: String, val label: String? = null, val query: String? = null, val user: Boolean = false) {
    /** What puts a conversation of this folder back in the inbox. */
    val toInbox: Kind
        get() = if (label == "TRASH") Kind.UNTRASH else if (user) Kind.UNMOVE else Kind.UNARCHIVE

    companion object {
        val Archive = Folder("Archive", query = "-in:inbox -in:trash -in:spam -in:drafts")
        val Trash = Folder("Trash", label = "TRASH")

        fun of(label: Label) = Folder(label.name, label = label.id, user = true)
    }
}

/** The snackbar text after [verb] was done to [rows]. */
fun doneText(verb: String, rows: List<ThreadRow>): String =
    if (rows.size == 1) "$verb “${rows[0].subject}”" else "$verb ${rows.size} conversations"
