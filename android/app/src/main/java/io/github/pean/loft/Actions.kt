package io.github.pean.loft

/**
 * What triage can do to a conversation. Each has an inverse, which is what Undo sends. LABEL and DISCARD are MOVE and
 * TRASH for a conversation that is not in the inbox, so that undoing them doesn't put it there. RELABEL moves from one
 * label, or the trash, to another: its arg is both, "to from".
 */
enum class Kind {
    ARCHIVE, UNARCHIVE, TRASH, UNTRASH, STAR, UNSTAR, UNREAD, READ, MOVE, UNMOVE, LABEL, UNLABEL, DISCARD, RESTORE, RELABEL, UNRELABEL;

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
            LABEL -> UNLABEL
            UNLABEL -> LABEL
            DISCARD -> RESTORE
            RESTORE -> DISCARD
            RELABEL -> UNRELABEL
            UNRELABEL -> RELABEL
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
            LABEL -> LabelChange(add = listOf(arg))
            UNLABEL -> LabelChange(remove = listOf(arg))
            DISCARD -> LabelChange(add = listOf("TRASH"))
            RESTORE -> LabelChange()
            RELABEL -> LabelChange(add = listOf(arg.substringBefore(' ')), remove = listOf(arg.substringAfter(' ')))
            UNRELABEL -> LabelChange(add = listOf(arg.substringAfter(' ')), remove = listOf(arg.substringBefore(' ')))
        }

    /** This action as it applies to [row], or null when it would change nothing. */
    fun forRow(row: ThreadRow): Kind? =
        when (this) {
            ARCHIVE -> takeIf { row.inbox }
            TRASH -> if (row.inbox) TRASH else DISCARD
            MOVE -> if (row.inbox) MOVE else LABEL
            UNMOVE -> if (row.inbox) UNLABEL else UNMOVE
            else -> this
        }

    /** The conversation's row after this action. */
    fun after(row: ThreadRow): ThreadRow =
        when (this) {
            ARCHIVE, TRASH, MOVE, DISCARD -> row.copy(inbox = false)
            UNARCHIVE, UNTRASH, UNMOVE -> row.copy(inbox = true)
            STAR -> row.copy(starred = true)
            UNSTAR -> row.copy(starred = false)
            UNREAD -> row.copy(unread = true)
            READ -> row.copy(unread = false)
            LABEL, UNLABEL, RESTORE, RELABEL, UNRELABEL -> row
        }
}

data class LabelChange(val add: List<String> = emptyList(), val remove: List<String> = emptyList())

data class Label(val id: String, val name: String)

/** The snackbar text after [verb] was done to [rows]. */
fun doneText(verb: String, rows: List<ThreadRow>): String =
    if (rows.size == 1) "$verb “${rows[0].subject}”" else "$verb ${rows.size} conversations"
