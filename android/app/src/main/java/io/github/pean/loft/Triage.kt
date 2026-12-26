package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** How long an action waits before it goes to Gmail, which is how long Undo can still cancel it. */
private const val UNDO_MS = 8_000L

/** The last action, which the snackbar offers to undo. */
data class UndoState(
    val batch: Long,
    val text: String,
    val steps: List<Step>,
    val arg: String,
    /** The lists read from Gmail, as they were before the action. */
    val before: Map<Place, List<ThreadRow>>,
)

/** Archiving, deleting, starring and moving: shown at once in the lists, sent to Gmail in order, and undoable. */
class Triage(
    private val scope: CoroutineScope,
    private val dao: LoftDao,
    private val outbox: Outbox,
    private val mailboxes: Mailboxes,
    private val conversations: Conversations,
    private val labels: Labels,
    private val say: (String) -> Unit,
    /** Undo took these conversations back (account/id keys). */
    private val undone: (Set<String>) -> Unit = {},
) {
    val undo = MutableStateFlow<UndoState?>(null)

    /**
     * Does [kind] to [rows]: the lists change at once, and the action goes to Gmail in order, after a pause when
     * [verb] is given so it can be undone. Without a verb it is quiet and goes straight away.
     */
    fun act(rows: List<ThreadRow>, kind: Kind, arg: String = "", verb: String? = null) {
        val steps = rows.mapNotNull { row -> kind.forRow(row)?.let { Step(row, it) } }
        if (steps.isEmpty()) {
            if (rows.isNotEmpty()) say("Already archived")
            return
        }
        val batch = outbox.nextBatch()
        val before = mailboxes.snapshot()
        scope.launch {
            val wait = if (verb != null) UNDO_MS else 0L
            dao.enqueue(steps.map { PendingRow(0, batch, it.row.account, it.row.id, it.kind.name, arg, System.currentTimeMillis() + wait) })
            mailboxes.apply(steps, arg)
            conversations.opened.value?.let { o -> steps.firstOrNull { it.row.key == o.key }?.let { conversations.opened.value = it.kind.after(o) } }
            keepInbox(steps.map { it.kind.after(it.row) })
            if (verb != null) undo.value = UndoState(batch, doneText(verb, steps.map { it.row }), steps, arg, before)
            delay(wait + 100)
            outbox.drain()
        }
    }

    /** Takes the last action back: cancelled if it hasn't gone to Gmail yet, otherwise reversed there. */
    fun undoLast() {
        val u = undo.value ?: return
        undo.value = null
        val batch = outbox.nextBatch()
        scope.launch {
            val waiting = dao.inBatch(u.batch).map { it.threadId }.toSet()
            dao.cancel(u.batch)
            mailboxes.restore(u.before, u.steps.map { it.row.key }.toSet())
            conversations.opened.value?.let { o -> u.steps.firstOrNull { it.row.key == o.key }?.let { conversations.opened.value = it.row } }
            keepInbox(u.steps.map { it.row })
            val sent = u.steps.filter { it.row.id !in waiting }
            if (sent.isNotEmpty()) {
                dao.enqueue(sent.map { PendingRow(0, batch, it.row.account, it.row.id, it.kind.inverse().name, u.arg, 0) })
                outbox.drain()
            }
            if (mailboxes.place.value !in u.before) mailboxes.readLive()
            undone(u.steps.map { it.row.key }.toSet())
        }
    }

    fun undoGone(batch: Long) {
        if (undo.value?.batch == batch) undo.value = null
    }

    /** Moves [rows] from the list they were picked in, [from], to [label]. */
    fun move(rows: List<ThreadRow>, label: Label, from: Place = mailboxes.place.value) {
        val account = rows.firstOrNull()?.account ?: return
        val (kind, arg) = from.moveTo(label.id) ?: run {
            say("Already in ${label.name}")
            return
        }
        labels.remember(account, label)
        act(rows, kind, arg, "Moved to ${label.name}:")
    }

    /** Makes the label and moves [rows] to it; [moved] is called once they are on their way, and not if the label can't be made. */
    fun createLabelAndMove(rows: List<ThreadRow>, name: String, moved: () -> Unit = {}) {
        val account = rows.firstOrNull()?.account ?: return
        val from = mailboxes.place.value
        scope.launch {
            try {
                move(rows, labels.create(account, name), from)
                moved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not create the label: ${e.message}")
            }
        }
    }

    /** Keeps the rows that are in the inbox on the phone, and drops the others. */
    private suspend fun keepInbox(rows: List<ThreadRow>) {
        val (inbox, others) = rows.partition { it.inbox }
        dao.putThreads(inbox)
        others.groupBy { it.account }.forEach { (a, rs) -> dao.dropThreads(a, rs.map { it.id }) }
    }
}
