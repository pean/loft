package io.github.pean.loft

const val INBOX = "INBOX"
const val STARRED = "STARRED"
const val TRASH = "TRASH"

/** loft's name for archived mail, which has no label in Gmail. */
const val ARCHIVE = "ARCHIVE"

/** Received mail that is not in the inbox. Gmail searches leave out trash and spam by themselves. */
const val ARCHIVE_QUERY = "-in:inbox -in:sent -in:drafts -in:chats"

/**
 * What the drawer opens: a label in one account, or in all of them when [account] is null,
 * or in the accounts of one [group] when that is set too.
 */
data class Mailbox(val account: String?, val label: String, val name: String, val group: String? = null) {
    /** Archive, the trash and your own labels: mail that is already sorted, where a short swipe right goes back to the inbox. */
    val isFolder: Boolean
        get() = label !in NOT_FOLDERS
}

private val NOT_FOLDERS = setOf(INBOX, STARRED, "DRAFT", "SENT")

val AllInboxes = Mailbox(null, INBOX, "All inboxes")
val AllStarred = Mailbox(null, STARRED, "All starred")
val AllSnoozed = Mailbox(null, SNOOZED, "All snoozed")

/** A group's inbox and starred, over the accounts in it. */
fun groupInbox(group: String) = Mailbox(null, INBOX, "$group inbox", group)

fun groupStarred(group: String) = Mailbox(null, STARRED, "$group starred", group)

fun groupSnoozed(group: String) = Mailbox(null, SNOOZED, "$group snoozed", group)

/** The conversations of the accounts in this mailbox's group; all of them when it has none. */
fun List<ThreadRow>.inGroup(mailbox: Mailbox, accounts: List<AccountRow>): List<ThreadRow> {
    val group = mailbox.group ?: return this
    val members = accounts.filter { it.groupName == group }.map { it.email }.toSet()
    return filter { it.account in members }
}

/** The mailboxes under each account, above its labels. */
fun mailboxesOf(account: String): List<Mailbox> =
    listOf(INBOX to "Inbox", "DRAFT" to "Drafts", "SENT" to "Sent", STARRED to "Starred", SNOOZED to "Snoozed", ARCHIVE to "Archive", TRASH to "Trash")
        .map { (label, name) -> Mailbox(account, label, name) }

/** A Gmail search, in one account or in all of them when [account] is null. */
data class Search(val query: String, val account: String?)

/** The list on screen: a mailbox, or a search made from it. */
data class Place(val mailbox: Mailbox, val search: Search? = null) {
    /** Read from Gmail when opened. Only inboxes are kept on the phone. */
    val isLive: Boolean
        get() = search != null || mailbox.label != INBOX

    val isFolder: Boolean
        get() = search == null && mailbox.isFolder

    /** Whether [kind] takes a conversation out of this list. Search results stay until they are deleted, like on desktop. */
    fun loses(kind: Kind, arg: String = ""): Boolean {
        val trashed = kind == Kind.TRASH || kind == Kind.DISCARD
        if (search != null) return trashed
        return when (mailbox.label) {
            INBOX -> trashed || kind == Kind.ARCHIVE || kind == Kind.MOVE
            TRASH -> kind == Kind.UNTRASH || kind == Kind.RESTORE || kind == Kind.RELABEL
            ARCHIVE -> trashed || kind == Kind.UNARCHIVE || kind == Kind.UNMOVE
            STARRED -> trashed || kind == Kind.UNSTAR
            // Out of Snoozed: deleted, brought back to the inbox, moved to a label, or snoozed to another time.
            SNOOZED -> trashed || kind == Kind.RELABEL || kind == Kind.UNMOVE || kind == Kind.UNLABEL
            else -> trashed || kind == Kind.RELABEL || (arg == mailbox.label && (kind == Kind.UNMOVE || kind == Kind.UNLABEL))
        }
    }

    /** The action, and its label, that moves a conversation from this folder to the inbox. */
    fun toInbox(): Pair<Kind, String> =
        when (mailbox.label) {
            TRASH -> Kind.UNTRASH to ""
            ARCHIVE -> Kind.UNARCHIVE to ""
            else -> Kind.UNMOVE to mailbox.label
        }

    /**
     * The action, and its label or labels, that moves a conversation from this list to [label]: out of the label or
     * the trash on screen, otherwise out of the inbox. Null when it is there already. Same rule as desktop's moveOp.
     */
    fun moveTo(label: String): Pair<Kind, String>? =
        when {
            !isFolder || mailbox.label == ARCHIVE -> Kind.MOVE to label
            mailbox.label == label -> null
            else -> Kind.RELABEL to "$label ${mailbox.label}"
        }

    /** The short swipe right. */
    val shortRight: Swipe
        get() = if (isFolder) Swipe.INBOX else Swipe.ARCHIVE

    /** The short swipe left. None in the trash, where everything is deleted already. */
    val shortLeft: Swipe?
        get() = if (canDelete) Swipe.DELETE else null

    val canDelete: Boolean
        get() = !isFolder || mailbox.label != TRASH
}

/** A list read from Gmail, as far as it has come. */
data class Live(
    val rows: List<ThreadRow> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    /** Gmail has more than loft asked for. */
    val more: Boolean = false,
    val error: String? = null,
    /** In Snoozed: what holds each conversation back, by account/id. */
    val snoozes: Map<String, SnoozeInfo> = emptyMap(),
)

val ThreadRow.key: String
    get() = "$account/$id"

/** One conversation and what is done to it. */
data class Step(val row: ThreadRow, val kind: Kind)

/** The list in [place] after [steps]. */
fun afterSteps(place: Place, rows: List<ThreadRow>, steps: List<Step>, arg: String): List<ThreadRow> {
    val byKey = steps.associateBy { it.row.key }
    return rows.mapNotNull { row ->
        val kind = byKey[row.key]?.kind
        when {
            kind == null -> row
            place.loses(kind, arg) -> null
            else -> kind.after(row)
        }
    }
}

/** [rows] with the conversations in [undone] as they were [before], those that had left included. */
fun restored(rows: List<ThreadRow>, before: List<ThreadRow>, undone: Set<String>): List<ThreadRow> =
    (rows.filter { it.key !in undone } + before.filter { it.key in undone }).sortedByDescending { it.dateMs }

/** The search operators offered as chips. */
val SearchOperators = listOf("from:", "to:", "has:attachment", "is:unread", "newer_than:7d")

/** Puts [operator] at [cursor] in [text], apart from the words around it. Gives the text and the new cursor. */
fun insertOperator(text: String, cursor: Int, operator: String): Pair<String, Int> {
    val before = text.take(cursor)
    val after = text.drop(cursor)
    val lead = if (before.isEmpty() || before.last().isWhitespace()) "" else " "
    // An operator that waits for a value gets no space after it.
    val tail = if (operator.endsWith(":") || after.startsWith(" ")) "" else " "
    val start = before + lead + operator + tail
    return start + after to start.length
}
