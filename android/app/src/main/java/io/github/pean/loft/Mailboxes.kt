package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Conversations read from Gmail per account: for one mailbox, and for a search or All starred. */
private const val MAILBOX_PAGE = 50
private const val WIDE_PAGE = 25

data class InboxState(
    val accounts: List<AccountRow> = emptyList(),
    val place: Place = Place(AllInboxes),
    val threads: List<ThreadRow> = emptyList(),
    /** Unread count per account email. */
    val unread: Map<String, Int> = emptyMap(),
    val refreshing: Boolean = false,
    val synced: Boolean = false,
    /** There are more conversations than these. */
    val more: Boolean = false,
    val error: String? = null,
    /** In Snoozed: what holds each conversation back, by account/id. */
    val snoozes: Map<String, SnoozeInfo> = emptyMap(),
)

/** Where the inboxes are in their sync with Gmail. */
private data class Sync(val running: Boolean = false, val done: Boolean = false, val error: String? = null)

/**
 * The list on screen. Inboxes are kept on the phone and synced; any other mailbox, and a search, is read from Gmail
 * when it is opened.
 */
class Mailboxes(
    private val scope: CoroutineScope,
    private val dao: LoftDao,
    private val gmail: GmailClient,
    private val tokens: Tokens,
    private val outbox: Outbox,
    private val bodies: Bodies,
    private val snoozes: Snoozes,
    /** Runs first in each sync: what is queued or being written goes to Gmail before the inboxes are read. */
    private val beforeSync: suspend () -> Unit,
) {
    val place = MutableStateFlow(Place(AllInboxes))

    /** The mailbox on screen and a search made from it, when they are read from Gmail. Gone when you leave them. */
    private val live = MutableStateFlow<Map<Place, Live>>(emptyMap())
    private var reading: Job? = null
    private val sync = MutableStateFlow(Sync())

    val state: StateFlow<InboxState> =
        combine(dao.accounts(), dao.threads(), place, sync, live) { accounts, inbox, place, sync, live ->
            val emails = accounts.map { it.email }.toSet()
            val unread = inbox.filter { it.unread }.groupingBy { it.account }.eachCount()
            if (place.isLive) {
                val list = live[place] ?: Live(loading = true)
                InboxState(
                    accounts = accounts,
                    place = place,
                    threads = list.rows.filter { it.account in emails }.inGroup(place.mailbox, accounts),
                    unread = unread,
                    refreshing = list.loading && list.loaded,
                    synced = list.loaded,
                    more = list.more,
                    error = list.error,
                    snoozes = list.snoozes,
                )
            } else {
                val account = place.mailbox.account
                InboxState(
                    accounts = accounts,
                    place = place,
                    threads = if (account == null) inbox.inGroup(place.mailbox, accounts) else inbox.filter { it.account == account },
                    unread = unread,
                    refreshing = sync.running,
                    synced = sync.done,
                    error = sync.error,
                )
            }
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), InboxState())

    /** Opens a mailbox from the drawer. */
    fun select(mailbox: Mailbox) {
        reading?.cancel()
        live.value = emptyMap()
        place.value = Place(mailbox)
        readLive()
    }

    /** Searches Gmail from the mailbox on screen, which is kept to come back to. */
    fun search(search: Search) {
        closeSearch()
        if (search.query.isBlank()) return
        place.value = place.value.copy(search = search)
        readLive()
    }

    fun closeSearch() {
        val at = place.value
        if (at.search == null) return
        reading?.cancel()
        live.value -= at
        place.value = Place(at.mailbox)
        // The mailbox may have been left half read.
        if (live.value[place.value]?.let { it.loaded && !it.loading } != true) readLive()
    }

    /** Reads the list on screen from Gmail, unless it is an inbox. */
    fun readLive() {
        val at = place.value
        if (!at.isLive) return
        reading?.cancel()
        live.value += at to (live.value[at] ?: Live()).copy(loading = true)
        reading = scope.launch {
            var got: Live
            do {
                val seq = outbox.batch
                // What was just done must have reached Gmail, or the answer would undo it here. Its own job, so that
                // leaving the mailbox doesn't stop an action halfway.
                scope.launch { outbox.settle() }.join()
                got = fetchLive(at)
            } while (seq != outbox.batch)
            if (at in live.value) live.value += at to got
        }
    }

    private suspend fun fetchLive(at: Place): Live = coroutineScope {
        val only = if (at.search != null) at.search.account else at.mailbox.account
        val max = if (at.search != null || only == null) WIDE_PAGE else MAILBOX_PAGE
        val old = live.value[at]?.rows.orEmpty()
        val oldSnoozes = live.value[at]?.snoozes.orEmpty()
        // Conversations that haven't changed since loft last saw them cost nothing more.
        val seen = (dao.threadList() + live.value.values.flatMap { it.rows }).associateBy { it.key }
        val group = if (at.search == null) at.mailbox.group else null
        val parts = dao.accountList().filter { (only == null || it.email == only) && (group == null || it.groupName == group) }.map { a ->
            async {
                try {
                    val token = tokens.get(a.email)
                    val page = gmail.list(token, at, max)
                    val known = page.stubs.mapNotNull { s -> seen[a.email + "/" + s.id]?.takeIf { it.historyId == s.historyId } }
                    val missing = page.stubs.map { it.id } - known.map { it.id }.toSet()
                    val rows = known + gmail.threads(token, a.email, missing)
                    // The search for archived mail matches single messages, so one that came back with a new message is left out.
                    val archive = at.search == null && at.mailbox.label == ARCHIVE
                    val held = page.stubs.mapNotNull { s -> s.snooze?.let { a.email + "/" + s.id to it } }.toMap()
                    Live(if (archive) rows.filter { !it.inbox } else rows, more = page.more, snoozes = held)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An account that failed keeps the rows it had.
                    Live(old.filter { it.account == a.email }, error = "${a.name}: ${e.message}", snoozes = oldSnoozes.filterKeys { it.startsWith(a.email + "/") })
                }
            }
        }.awaitAll()
        val held = parts.flatMap { it.snoozes.entries }.associate { it.key to it.value }
        val rows = parts.flatMap { it.rows }
        Live(
            // Snoozed comes in the order it comes back; the rest newest first.
            rows = if (at.search == null && at.mailbox.label == SNOOZED) rows.sortedWith(compareBy<ThreadRow> { held[it.key]?.until }.thenByDescending { it.dateMs })
            else rows.sortedByDescending { it.dateMs },
            loaded = true,
            more = parts.any { it.more },
            error = parts.firstNotNullOfOrNull { it.error },
            snoozes = held,
        )
    }

    /** What holds [key] back, in the Snoozed list on screen. */
    fun snoozeOf(key: String): SnoozeInfo? = live.value[place.value]?.snoozes?.get(key)

    /** What the lists read from Gmail hold now, to put back on Undo. */
    fun snapshot(): Map<Place, List<ThreadRow>> = live.value.mapValues { it.value.rows }

    /** Shows [steps] in the lists read from Gmail, before they have reached it. */
    fun apply(steps: List<Step>, arg: String) {
        live.value = live.value.mapValues { (at, list) -> list.copy(rows = afterSteps(at, list.rows, steps, arg)) }
    }

    /** Puts the conversations in [keys] back as they were in [before]. */
    fun restore(before: Map<Place, List<ThreadRow>>, keys: Set<String>) {
        live.value = live.value.mapValues { (at, list) -> before[at]?.let { list.copy(rows = restored(list.rows, it, keys)) } ?: list }
    }

    /**
     * Reads the mailbox on screen and syncs the inbox of every account into the cache. Called on open, every minute
     * while open, and on pull. A search is only made again when [pulled], so its results stay put while you go through them.
     */
    fun refresh(pulled: Boolean = false) {
        if (pulled || (place.value.search == null && reading?.isActive != true)) readLive()
        if (sync.value.running) return
        sync.value = sync.value.copy(running = true)
        scope.launch {
            var error: String? = null
            try {
                beforeSync()
                coroutineScope {
                    dao.accountList().map { a ->
                        async {
                            try {
                                syncAccount(a)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = "${a.name}: ${e.message}"
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                sync.value = Sync(running = false, done = true, error = error)
            }
        }
    }

    private suspend fun syncAccount(a: AccountRow) {
        val token = tokens.get(a.email)
        // What is snoozed and due comes back first, so that it is in what is read next.
        try {
            snoozes.wake(a.email, token)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The inbox is read all the same; the next check tries again.
        }
        val stubs = gmail.inbox(token)
        val known = dao.known(a.email).associate { it.id to it.historyId }
        // Conversations with actions on their way stay as the phone has them.
        val busy = dao.busy(a.email).toSet()
        val stale = stubs.filter { it.id !in busy && known[it.id] != it.historyId }.map { it.id }
        dao.putThreads(gmail.threads(token, a.email, stale).filter { it.inbox })
        val gone = known.keys - stubs.map { it.id }.toSet() - busy
        gone.chunked(500).forEach { dao.dropThreads(a.email, it) }
        withContext(Dispatchers.IO) { bodies.keepOnly(a.email, stubs.map { it.id }.toSet()) }
    }
}
