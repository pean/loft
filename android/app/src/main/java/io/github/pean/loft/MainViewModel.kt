package io.github.pean.loft

import android.accounts.Account
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify"

/** Chip colours are handed out in order: an index into the pastels in Ui.kt. */
private const val CHIP_COLOURS = 6

/** Seconds between conversations fetched ahead, which stays well under Gmail's quota. */
private const val PREFETCH_EVERY = 3_000L

private const val IMAGES_OFF = "images_off"

/** How long an action waits before it goes to Gmail, which is how long Undo can still cancel it. */
private const val UNDO_MS = 8_000L

private const val RECENT_LABELS = 5

/** The last action, which the snackbar offers to undo. */
data class UndoState(val batch: Long, val text: String, val rows: List<ThreadRow>, val kind: Kind, val arg: String)

class NeedsConsent(email: String) : Exception("$email needs access again")

/** An account that was approved but is not saved until it has a name. */
data class PendingAccount(val email: String, val suggestedName: String)

data class InboxState(
    val accounts: List<AccountRow> = emptyList(),
    /** The account whose inbox is shown, or null for all inboxes. */
    val selected: String? = null,
    val threads: List<ThreadRow> = emptyList(),
    /** Unread count per account email. */
    val unread: Map<String, Int> = emptyMap(),
    val refreshing: Boolean = false,
    val synced: Boolean = false,
    val error: String? = null,
)

/** What a folder view shows: the conversations, read from Gmail when it is opened and kept only in memory. */
data class Browsed(val rows: List<ThreadRow> = emptyList(), val loading: Boolean = false, val error: String? = null)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app, LoftDb::class.java, "loft.db").addMigrations(Migration1To2).build()
    private val dao = db.dao()
    private val gmail = GmailClient()
    private val bodies = Bodies(File(app.filesDir, "conversations"))
    private val prefs = app.getSharedPreferences("loft", Context.MODE_PRIVATE)

    private val selected = MutableStateFlow<String?>(null)
    private val sync = MutableStateFlow(Triple(false, false, null as String?))

    val pending = MutableStateFlow<PendingAccount?>(null)
    val message = MutableStateFlow<String?>(null)

    val state: StateFlow<InboxState> =
        combine(dao.accounts(), dao.threads(), selected, sync) { accounts, all, sel, (refreshing, synced, error) ->
            val shown = if (sel == null) all else all.filter { it.account == sel }
            InboxState(
                accounts = accounts,
                selected = sel.takeIf { s -> accounts.any { it.email == s } },
                threads = shown,
                unread = all.filter { it.unread }.groupingBy { it.account }.eachCount(),
                refreshing = refreshing,
                synced = synced,
                error = error,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxState())

    fun select(email: String?) {
        selected.value = email
        if (folder.value != null) reloadFolder()
    }

    /** The folder being read, or null for the inbox. */
    val folder = MutableStateFlow<Folder?>(null)
    val browsed = MutableStateFlow(Browsed())
    private var browsing: Job? = null

    fun showFolder(f: Folder?) {
        folder.value = f
        reloadFolder()
    }

    fun reloadFolder() {
        browsing?.cancel()
        val f = folder.value
        if (f == null) {
            browsed.value = Browsed()
            return
        }
        browsed.value = Browsed(loading = true)
        browsing =
            viewModelScope.launch {
                try {
                    val accounts = dao.accountList().filter { selected.value == null || it.email == selected.value }
                    val rows =
                        coroutineScope {
                            accounts.map { a ->
                                async {
                                    val token = tokenFor(a.email)
                                    gmail.threads(token, a.email, gmail.list(token, f).map { it.id })
                                }
                            }.awaitAll().flatten()
                        }
                    browsed.value = Browsed(rows.sortedByDescending { it.dateMs })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    browsed.value = Browsed(error = "Could not read ${f.name}: ${e.message}")
                }
            }
    }

    /** Puts conversations of the folder being read back in the inbox. */
    fun toInbox(rows: List<ThreadRow>) {
        val f = folder.value ?: return
        act(rows, f.toInbox, f.label.orEmpty(), "Moved to the inbox:")
    }

    val undo = MutableStateFlow<UndoState?>(null)
    private var batchSeq = System.currentTimeMillis()
    private val drainLock = Mutex()
    private val labelCache = mutableMapOf<String, List<Label>>()

    /**
     * Does [kind] to [rows]: the inbox changes at once, and the action goes to Gmail in order, after a pause when
     * [verb] is given so it can be undone. Without a verb it is quiet and goes straight away.
     */
    fun act(rows: List<ThreadRow>, kind: Kind, arg: String = "", verb: String? = null) {
        if (rows.isEmpty()) return
        val batch = ++batchSeq
        viewModelScope.launch {
            val wait = if (verb != null) UNDO_MS else 0L
            dao.enqueue(rows.map { PendingRow(0, batch, it.account, it.id, kind.name, arg, System.currentTimeMillis() + wait) })
            applyHere(rows, kind)
            if (kind == Kind.UNARCHIVE || kind == Kind.UNTRASH || kind == Kind.UNMOVE) {
                browsed.value = browsed.value.copy(rows = browsed.value.rows.filterNot { r -> rows.any { it.account == r.account && it.id == r.id } })
            }
            if (verb != null) undo.value = UndoState(batch, doneText(verb, rows), rows, kind, arg)
            delay(wait + 100)
            drain()
        }
    }

    private suspend fun applyHere(rows: List<ThreadRow>, kind: Kind) {
        dao.putThreads(rows.mapNotNull { kind.applyTo(it) })
        rows.filter { kind.applyTo(it) == null }.groupBy { it.account }.forEach { (a, rs) -> dao.dropThreads(a, rs.map { it.id }) }
    }

    /** Takes the last action back: cancelled if it hasn't gone to Gmail yet, otherwise reversed there. */
    fun undoLast() {
        val u = undo.value ?: return
        undo.value = null
        viewModelScope.launch {
            val waiting = dao.inBatch(u.batch).map { it.threadId }.toSet()
            dao.cancel(u.batch)
            if (u.kind == Kind.UNARCHIVE || u.kind == Kind.UNTRASH || u.kind == Kind.UNMOVE) {
                // These came from a folder: the inbox gives them up again and the folder gets them back.
                u.rows.groupBy { it.account }.forEach { (a, rs) -> dao.dropThreads(a, rs.map { it.id }) }
                val b = browsed.value
                if (folder.value != null) browsed.value = b.copy(rows = (b.rows + u.rows.filter { r -> b.rows.none { it.account == r.account && it.id == r.id } }).sortedByDescending { it.dateMs })
            } else {
                dao.putThreads(u.rows)
            }
            val sent = u.rows.filter { it.id !in waiting }
            if (sent.isNotEmpty()) {
                val batch = ++batchSeq
                dao.enqueue(sent.map { PendingRow(0, batch, it.account, it.id, u.kind.inverse().name, u.arg, 0) })
                drain()
            }
        }
    }

    fun undoGone(batch: Long) {
        if (undo.value?.batch == batch) undo.value = null
    }

    /** Sends the queue to Gmail in order. What can't go for lack of network stays for the next try. */
    suspend fun drain() =
        drainLock.withLock {
            while (true) {
                val p = dao.nextReady(System.currentTimeMillis()) ?: break
                try {
                    gmail.perform(tokenFor(p.account), p.threadId, Kind.valueOf(p.kind), p.arg)
                    dao.done(p.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GmailException) {
                    // A refusal that will not change (the conversation is gone, say) is dropped; the rest waits.
                    if (e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429) {
                        dao.done(p.id)
                        message.value = "Gmail refused to ${p.kind.lowercase()} a conversation: ${e.message}"
                    } else {
                        break
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }

    fun recents(account: String): List<Label> =
        prefs.getString("recent_$account", "").orEmpty().lines().filter { it.contains('\t') }.map { Label(it.substringBefore('\t'), it.substringAfter('\t')) }

    private fun remember(account: String, label: Label) {
        val list = (listOf(label) + recents(account).filter { it.id != label.id }).take(RECENT_LABELS)
        prefs.edit { putString("recent_$account", list.joinToString("\n") { it.id + "\t" + it.name }) }
    }

    /** The account's labels, from Gmail the first time. */
    suspend fun labels(account: String): List<Label> =
        labelCache[account] ?: gmail.labels(tokenFor(account)).also { labelCache[account] = it }

    fun move(rows: List<ThreadRow>, label: Label) {
        val account = rows.firstOrNull()?.account ?: return
        remember(account, label)
        act(rows, Kind.MOVE, label.id, "Moved to ${label.name}:")
    }

    fun createLabelAndMove(rows: List<ThreadRow>, name: String) {
        val account = rows.firstOrNull()?.account ?: return
        viewModelScope.launch {
            try {
                val label = gmail.createLabel(tokenFor(account), name)
                labelCache.remove(account)
                move(rows, label)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Could not create the label: ${e.message}"
            }
        }
    }

    /** The conversation on screen, as its row was when it was tapped. */
    val opened = MutableStateFlow<ThreadRow?>(null)
    val conversation = MutableStateFlow(Conversation())
    private var loading: Job? = null

    /** Senders whose images are turned off, by address. */
    val imagesOff = MutableStateFlow(prefs.getStringSet(IMAGES_OFF, emptySet())!!.toSet())

    fun open(row: ThreadRow) {
        loading?.cancel()
        conversation.value = Conversation()
        opened.value = row
        if (row.unread && folder.value == null) act(listOf(row), Kind.READ)
    }

    fun close() {
        loading?.cancel()
        opened.value = null
        conversation.value = Conversation()
    }

    /** Shows the conversation from the phone, then from Gmail if it has changed since. */
    fun load(row: ThreadRow) {
        loading?.cancel()
        loading = viewModelScope.launch {
            val cached = withContext(Dispatchers.IO) { bodies.read(row.account, row.id) }
            if (cached != null) {
                show(row.account, cached)
                if (isFresh(cached, row) && missingImages(cached).isEmpty()) return@launch
            } else {
                conversation.value = conversation.value.copy(error = null)
            }
            try {
                fetchConversation(row) { show(row.account, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (conversation.value.messages == null) {
                    conversation.value = Conversation(error = "Could not load the conversation: ${e.message}")
                }
            }
        }
    }

    private suspend fun show(account: String, thread: JSONObject) {
        conversation.value = Conversation(withContext(Dispatchers.Default) { parseMessages(account, thread) })
    }

    /** Reads a conversation from Gmail and keeps it. [onText] gets it before its inline images are fetched. */
    private suspend fun fetchConversation(row: ThreadRow, onText: suspend (JSONObject) -> Unit = {}) {
        val token = tokenFor(row.account)
        val thread = gmail.fullThread(token, row.id)
        val missing = missingImages(thread)
        onText(thread)
        if (missing.isNotEmpty()) {
            missing.forEach { it.fill(gmail.attachment(token, it.messageId, it.attachmentId)) }
            onText(thread)
        }
        // The account may have been removed while this was on its way.
        if (dao.accountList().any { it.email == row.account }) withContext(Dispatchers.IO) { bodies.write(row.account, thread) }
    }

    /** Fetches inbox conversations the phone doesn't have, newest first, until cancelled. */
    suspend fun prefetch() {
        val failed = mutableSetOf<String>()
        while (true) {
            delay(PREFETCH_EVERY)
            val rows = dao.threadList()
            val next = withContext(Dispatchers.IO) {
                rows.firstOrNull { it.account + "/" + it.id !in failed && !bodies.has(it.account, it.id) }
            } ?: continue
            try {
                fetchConversation(next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Opening it tries again and says what went wrong.
                failed += next.account + "/" + next.id
            }
        }
    }

    fun setImages(sender: String, on: Boolean) {
        imagesOff.value = if (on) imagesOff.value - sender else imagesOff.value + sender
        prefs.edit { putStringSet(IMAGES_OFF, imagesOff.value) }
    }

    private fun startOutside(intent: Intent, nothing: String) {
        try {
            getApplication<Application>().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            message.value = nothing
        }
    }

    fun openLink(url: String) {
        if (openable(url)) startOutside(Intent(Intent.ACTION_VIEW, url.trim().toUri()), "No app opens this link")
    }

    /** Downloads an attachment and hands it to the app that opens its kind. */
    fun openAttachment(account: String, a: Attachment) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val name = safeFilename(a.filename)
                val data = gmail.attachment(tokenFor(account), a.messageId, a.attachmentId)
                val file = withContext(Dispatchers.IO) {
                    val dir = File(app.cacheDir, "attachments/${safeFilename(a.messageId)}").apply { mkdirs() }
                    File(dir, name).apply { writeBytes(decodeData(data)) }
                }
                // Senders often call everything octet-stream; the file name knows better.
                val byName = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                val type = if (a.mimeType.isEmpty() || a.mimeType == "application/octet-stream") byName ?: "application/octet-stream" else a.mimeType
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                startOutside(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "No app on this phone opens $name",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Could not open ${a.filename}: ${e.message}"
            }
        }
    }

    private suspend fun tokenFor(email: String): String =
        suspendCancellableCoroutine { cont ->
            val request =
                AuthorizationRequest.builder()
                    .setRequestedScopes(listOf(Scope(GMAIL_MODIFY)))
                    .setAccount(Account(email, "com.google"))
                    .build()
            Identity.getAuthorizationClient(getApplication<Application>())
                .authorize(request)
                .addOnSuccessListener { result ->
                    val token = result.accessToken
                    if (result.hasResolution() || token == null) cont.resumeWithException(NeedsConsent(email))
                    else cont.resume(token)
                }
                .addOnFailureListener { cont.resumeWithException(it) }
        }

    /** Reads the inbox of every account into the cache. Called on open, every minute while open, and on pull. */
    fun refresh() {
        if (sync.value.first) return
        sync.value = sync.value.copy(first = true)
        viewModelScope.launch {
            var error: String? = null
            try {
                drain()
                val accounts = dao.accountList()
                coroutineScope {
                    accounts.map { a ->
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
                sync.value = Triple(false, true, error)
            }
        }
    }

    private suspend fun syncAccount(a: AccountRow) {
        val token = tokenFor(a.email)
        val stubs = gmail.inbox(token)
        val known = dao.known(a.email).associate { it.id to it.historyId }
        // Conversations with actions on their way stay as the phone has them.
        val busy = dao.busy(a.email).toSet()
        val stale = stubs.filter { it.id !in busy && known[it.id] != it.historyId }.map { it.id }
        dao.putThreads(gmail.threads(token, a.email, stale))
        val gone = known.keys - stubs.map { it.id }.toSet() - busy
        gone.chunked(500).forEach { dao.dropThreads(a.email, it) }
        withContext(Dispatchers.IO) { bodies.keepOnly(a.email, stubs.map { it.id }.toSet()) }
    }

    /** The user approved an account in Google's picker: find its address and ask for a name. */
    fun authorized(token: String) {
        viewModelScope.launch {
            try {
                val email = gmail.profileEmail(token)
                if (dao.accountList().any { it.email.equals(email, ignoreCase = true) }) {
                    message.value = "$email is already added"
                } else {
                    pending.value = PendingAccount(email, suggestedName(email))
                }
            } catch (e: Exception) {
                message.value = "Could not add the account: ${e.message}"
            }
        }
    }

    fun savePending(name: String) {
        val p = pending.value ?: return
        pending.value = null
        viewModelScope.launch {
            val accounts = dao.accountList()
            val hue = accounts.size % CHIP_COLOURS
            dao.putAccount(AccountRow(p.email, name.trim().ifEmpty { p.suggestedName }, hue, (accounts.maxOfOrNull { it.position } ?: -1) + 1))
            refresh()
        }
    }

    fun rename(email: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { dao.rename(email, name.trim()) }
    }

    /** Signs the account out of loft and deletes its cache. */
    fun remove(email: String) {
        if (selected.value == email) selected.value = null
        viewModelScope.launch {
            dao.deleteThreads(email)
            dao.deletePending(email)
            dao.deleteAccount(email)
            withContext(Dispatchers.IO) { bodies.deleteAccount(email) }
            try {
                val request =
                    RevokeAccessRequest.builder()
                        .setAccount(Account(email, "com.google"))
                        .setScopes(listOf(Scope(GMAIL_MODIFY)))
                        .build()
                Identity.getAuthorizationClient(getApplication<Application>()).revokeAccess(request)
            } catch (_: Exception) {
                // The cache is gone either way; the grant can be removed in Google's account settings.
            }
        }
    }

    fun messageShown() {
        message.value = null
    }
}
