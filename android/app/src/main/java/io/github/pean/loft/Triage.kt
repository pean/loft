package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
    private val snoozes: Snoozes,
    private val say: (String) -> Unit,
    /** Undo took these conversations back (account/id keys). */
    private val undone: (Set<String>) -> Unit = {},
) {
    val undo = MutableStateFlow<UndoState?>(null)

    /** Conversations (account/id keys) on their way out, while Gmail is asked for the label they go to. */
    val busy = MutableStateFlow<Set<String>>(emptySet())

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

    private fun inSnoozed(place: Place) = place.search == null && place.mailbox.label == SNOOZED

    /**
     * Snoozes [rows] until [until]: they leave the inbox under the account's label for that time, and come back then.
     * In Snoozed it changes the time, by swapping the label each conversation has.
     */
    fun snooze(rows: List<ThreadRow>, until: LocalDateTime) {
        val here = mailboxes.place.value
        whileBusy(rows) {
            for ((account, mine) in rows.groupBy { it.account }) {
                val label = try {
                    snoozes.label(account, until)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    say("Could not snooze: ${e.message}")
                    continue
                }
                val verb = "Snoozed until ${snoozeText(until)}:"
                if (inSnoozed(here)) {
                    mine.groupBy { mailboxes.snoozeOf(it.key)?.label }.forEach { (old, group) ->
                        if (old == null) act(group, Kind.MOVE, label.id, verb) else act(group, Kind.RELABEL, "${label.id} $old", verb)
                    }
                } else {
                    act(mine, Kind.MOVE, label.id, verb)
                }
            }
        }
    }

    /** Takes [rows] back to the inbox from the list on screen: out of the folder, or out of Snoozed, which wakes them now. */
    fun toInbox(rows: List<ThreadRow>) {
        val here = mailboxes.place.value
        if (inSnoozed(here)) {
            rows.groupBy { mailboxes.snoozeOf(it.key)?.label }.forEach { (old, group) ->
                if (old != null) act(group, Kind.UNMOVE, old, "Moved to the inbox:")
            }
        } else {
            val (kind, arg) = here.toInbox()
            act(rows, kind, arg, "Moved to the inbox:")
        }
    }

    /** Moves [rows] from the list they were picked in, [from], to [label]. */
    fun move(rows: List<ThreadRow>, label: Label, from: Place = mailboxes.place.value) {
        val account = rows.firstOrNull()?.account ?: return
        if (inSnoozed(from)) {
            // Out of whichever snooze label each one has, into this one.
            labels.remember(account, label)
            rows.groupBy { mailboxes.snoozeOf(it.key)?.label }.forEach { (old, group) ->
                if (old == null) act(group, Kind.LABEL, label.id, "Moved to ${label.name}:")
                else act(group, Kind.RELABEL, "${label.id} $old", "Moved to ${label.name}:")
            }
            return
        }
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
        whileBusy(rows) {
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

    private fun whileBusy(rows: List<ThreadRow>, work: suspend () -> Unit) {
        val keys = rows.map { it.key }.toSet()
        busy.update { it + keys }
        scope.launch { work() }.invokeOnCompletion { busy.update { it - keys } }
    }

    /** Keeps the rows that are in the inbox on the phone, and drops the others. */
    private suspend fun keepInbox(rows: List<ThreadRow>) {
        val (inbox, others) = rows.partition { it.inbox }
        dao.putThreads(inbox)
        others.groupBy { it.account }.forEach { (a, rs) -> dao.dropThreads(a, rs.map { it.id }) }
    }
}
