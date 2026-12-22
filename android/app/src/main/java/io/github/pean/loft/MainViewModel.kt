package io.github.pean.loft

import android.accounts.Account
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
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
import java.io.IOException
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
/** Seconds between conversations fetched ahead, which stays well under Gmail's quota. */
private const val PREFETCH_EVERY = 3_000L

// Not "images_off": choices from before images were off by default are dropped on purpose.
private const val IMAGES_ON = "images_on"

/** How long an action waits before it goes to Gmail, which is how long Undo can still cancel it. */
private const val UNDO_MS = 8_000L

private const val RECENT_LABELS = 5

private const val FOLDED = "folded"

private const val WRITING = "writing"

/** Conversations read from Gmail per account: for one mailbox, and for a search or All starred. */
private const val MAILBOX_PAGE = 50
private const val WIDE_PAGE = 25

/** The last action, which the snackbar offers to undo. */
data class UndoState(
    val batch: Long,
    val text: String,
    val steps: List<Step>,
    val arg: String,
    /** The lists read from Gmail, as they were before the action. */
    val before: Map<Place, List<ThreadRow>>,
)

class NeedsConsent(email: String) : Exception("$email needs access again")

/** An account that was approved but is not saved until it has a name. */
data class PendingAccount(val email: String, val suggestedName: String)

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
)

class MainViewModel
@JvmOverloads
constructor(
    app: Application,
    private val gmail: GmailClient = GmailClient(),
    /** Stands in for Google's sign-in in tests. */
    private val testToken: ((String) -> String)? = null,
) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app, LoftDb::class.java, "loft.db").addMigrations(Migration1To2, Migration2To3, Migration3To4, Migration4To5).build()
    private val dao = db.dao()
    private val bodies = Bodies(File(app.filesDir, "conversations"))
    private val prefs = app.getSharedPreferences("loft", Context.MODE_PRIVATE)

    private val place = MutableStateFlow(Place(AllInboxes))
    /** The mailbox on screen and a search made from it, when they are read from Gmail. Gone when you leave them. */
    private val live = MutableStateFlow<Map<Place, Live>>(emptyMap())
    private var reading: Job? = null
    private val sync = MutableStateFlow(Triple(false, false, null as String?))

    val pending = MutableStateFlow<PendingAccount?>(null)
    val message = MutableStateFlow<String?>(null)

    val composer = Composer(
        viewModelScope, gmail, ::tokenFor, File(app.filesDir, "writing"),
        load = { prefs.getString(WRITING, null) },
        persist = { prefs.edit { putString(WRITING, it) } },
        say = { message.value = it },
        onGmailChanged = ::mailChanged,
    )

    val state: StateFlow<InboxState> =
        combine(dao.accounts(), dao.threads(), place, sync, live) { accounts, inbox, place, (refreshing, synced, error), live ->
            val emails = accounts.map { it.email }.toSet()
            val unread = inbox.filter { it.unread }.groupingBy { it.account }.eachCount()
            if (place.isLive) {
                val list = live[place] ?: Live(loading = true)
                InboxState(
                    accounts = accounts,
                    place = place,
                    threads = list.rows.filter { it.account in emails },
                    unread = unread,
                    refreshing = list.loading && list.loaded,
                    synced = list.loaded,
                    more = list.more,
                    error = list.error,
                )
            } else {
                val account = place.mailbox.account
                InboxState(
                    accounts = accounts,
                    place = place,
                    threads = if (account == null) inbox else inbox.filter { it.account == account },
                    unread = unread,
                    refreshing = refreshing,
                    synced = synced,
                    error = error,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxState())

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
    private fun readLive() {
        val at = place.value
        if (!at.isLive) return
        reading?.cancel()
        live.value += at to (live.value[at] ?: Live()).copy(loading = true)
        reading = viewModelScope.launch {
            var got: Live
            do {
                val seq = batchSeq
                // What was just done must have reached Gmail, or the answer would undo it here. Its own job, so that
                // leaving the mailbox doesn't stop an action halfway.
                viewModelScope.launch {
                    dao.hurry()
                    drain()
                }.join()
                got = fetchLive(at)
            } while (seq != batchSeq)
            if (at in live.value) live.value += at to got
        }
    }

    private suspend fun fetchLive(at: Place): Live = coroutineScope {
        val only = if (at.search != null) at.search.account else at.mailbox.account
        val max = if (at.search != null || only == null) WIDE_PAGE else MAILBOX_PAGE
        val old = live.value[at]?.rows.orEmpty()
        // Conversations that haven't changed since loft last saw them cost nothing more.
        val seen = (dao.threadList() + live.value.values.flatMap { it.rows }).associateBy { it.key }
        val parts = dao.accountList().filter { only == null || it.email == only }.map { a ->
            async {
                try {
                    val token = tokenFor(a.email)
                    val page = gmail.list(token, at, max)
                    val known = page.stubs.mapNotNull { s -> seen[a.email + "/" + s.id]?.takeIf { it.historyId == s.historyId } }
                    val missing = page.stubs.map { it.id } - known.map { it.id }.toSet()
                    val rows = known + gmail.threads(token, a.email, missing)
                    // The search for archived mail matches single messages, so one that came back with a new message is left out.
                    val archive = at.search == null && at.mailbox.label == ARCHIVE
                    Live(if (archive) rows.filter { !it.inbox } else rows, more = page.more)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An account that failed keeps the rows it had.
                    Live(old.filter { it.account == a.email }, error = "${a.name}: ${e.message}")
                }
            }
        }.awaitAll()
        Live(
            rows = parts.flatMap { it.rows }.sortedByDescending { it.dateMs },
            loaded = true,
            more = parts.any { it.more },
            error = parts.firstNotNullOfOrNull { it.error },
        )
    }

    /** Folded sections of the drawer, by "a:<email>" and "l:<email>" like on desktop. Kept between launches. */
    val folded = MutableStateFlow(prefs.getStringSet(FOLDED, emptySet())!!.toSet())

    fun fold(section: String) {
        folded.value = if (section in folded.value) folded.value - section else folded.value + section
        prefs.edit { putStringSet(FOLDED, folded.value) }
    }

    /** Each account's own labels, for the drawer and the label sheet. */
    val labels = MutableStateFlow<Map<String, List<Label>>>(emptyMap())

    /** Asks Gmail for the labels again. An account that can't be reached keeps those it had. */
    fun refreshLabels() {
        viewModelScope.launch {
            dao.accountList().forEach { a ->
                launch {
                    try {
                        // Read first, then add: the accounts answer in any order.
                        val own = gmail.labels(tokenFor(a.email))
                        labels.value += a.email to own
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                }
            }
        }
    }

    val undo = MutableStateFlow<UndoState?>(null)
    private var batchSeq = System.currentTimeMillis()
    private val drainLock = Mutex()

    /**
     * Does [kind] to [rows]: the lists change at once, and the action goes to Gmail in order, after a pause when
     * [verb] is given so it can be undone. Without a verb it is quiet and goes straight away.
     */
    fun act(rows: List<ThreadRow>, kind: Kind, arg: String = "", verb: String? = null) {
        val steps = rows.mapNotNull { row -> kind.forRow(row)?.let { Step(row, it) } }
        if (steps.isEmpty()) {
            if (rows.isNotEmpty()) message.value = "Already archived"
            return
        }
        val batch = ++batchSeq
        val before = live.value.mapValues { it.value.rows }
        viewModelScope.launch {
            val wait = if (verb != null) UNDO_MS else 0L
            dao.enqueue(steps.map { PendingRow(0, batch, it.row.account, it.row.id, it.kind.name, arg, System.currentTimeMillis() + wait) })
            applyHere(steps, arg)
            if (verb != null) undo.value = UndoState(batch, doneText(verb, steps.map { it.row }), steps, arg, before)
            delay(wait + 100)
            drain()
        }
    }

    private suspend fun applyHere(steps: List<Step>, arg: String) {
        live.value = live.value.mapValues { (at, list) -> list.copy(rows = afterSteps(at, list.rows, steps, arg)) }
        opened.value?.let { o -> steps.firstOrNull { it.row.key == o.key }?.let { opened.value = it.kind.after(o) } }
        keepInbox(steps.map { it.kind.after(it.row) })
    }

    /** Keeps the rows that are in the inbox on the phone, and drops the others. */
    private suspend fun keepInbox(rows: List<ThreadRow>) {
        val (inbox, others) = rows.partition { it.inbox }
        dao.putThreads(inbox)
        others.groupBy { it.account }.forEach { (a, rs) -> dao.dropThreads(a, rs.map { it.id }) }
    }

    /** Takes the last action back: cancelled if it hasn't gone to Gmail yet, otherwise reversed there. */
    fun undoLast() {
        val u = undo.value ?: return
        undo.value = null
        val batch = ++batchSeq
        viewModelScope.launch {
            val waiting = dao.inBatch(u.batch).map { it.threadId }.toSet()
            dao.cancel(u.batch)
            val keys = u.steps.map { it.row.key }.toSet()
            live.value = live.value.mapValues { (at, list) -> 
                // A list opened since then is read again below instead.
                u.before[at]?.let { list.copy(rows = restored(list.rows, it, keys)) } ?: list
            }
            opened.value?.let { o -> u.steps.firstOrNull { it.row.key == o.key }?.let { opened.value = it.row } }
            keepInbox(u.steps.map { it.row })
            val sent = u.steps.filter { it.row.id !in waiting }
            if (sent.isNotEmpty()) {
                dao.enqueue(sent.map { PendingRow(0, batch, it.row.account, it.row.id, it.kind.inverse().name, u.arg, 0) })
                drain()
            }
            if (place.value !in u.before) readLive()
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
        labels.value[account] ?: gmail.labels(tokenFor(account)).also { labels.value += account to it }

    /** Moves [rows] from the list they were picked in, [from], to [label]. */
    fun move(rows: List<ThreadRow>, label: Label, from: Place = place.value) {
        val account = rows.firstOrNull()?.account ?: return
        val (kind, arg) = from.moveTo(label.id) ?: run {
            message.value = "Already in ${label.name}"
            return
        }
        remember(account, label)
        act(rows, kind, arg, "Moved to ${label.name}:")
    }

    fun createLabelAndMove(rows: List<ThreadRow>, name: String) {
        val account = rows.firstOrNull()?.account ?: return
        val from = place.value
        viewModelScope.launch {
            try {
                val label = gmail.createLabel(tokenFor(account), name)
                labels.value -= account
                move(rows, label, from)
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

    /** Senders whose remote images are allowed, by address. Everyone else's stay off. */
    val imagesOn = MutableStateFlow(prefs.getStringSet(IMAGES_ON, emptySet())!!.toSet())

    fun open(row: ThreadRow) {
        loading?.cancel()
        conversation.value = Conversation()
        opened.value = row
    }

    fun close() {
        loading?.cancel()
        opened.value = null
        conversation.value = Conversation()
    }

    /**
     * Shows the conversation from the phone, then from Gmail if it has changed since. It counts as read once it shows:
     * not before, or Gmail's answer would no longer say which messages were unread.
     */
    fun load(row: ThreadRow) {
        loading?.cancel()
        loading = viewModelScope.launch {
            var unread = row.unread
            suspend fun showNow(thread: JSONObject) {
                show(row.account, thread, findUnread = row.unread)
                if (unread) act(listOf(row), Kind.READ)
                unread = false
            }
            val cached = withContext(Dispatchers.IO) { bodies.read(row.account, row.id) }
            if (cached != null) {
                if (isFresh(cached, row)) {
                    showNow(cached)
                    if (missingImages(cached).isEmpty()) return@launch
                } else {
                    // What was unread in an old copy says nothing about now.
                    show(row.account, cached, findUnread = false)
                }
            } else {
                conversation.value = conversation.value.copy(error = null)
            }
            try {
                fetchConversation(row) { showNow(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (conversation.value.messages == null) {
                    conversation.value = Conversation(error = "Could not load the conversation: ${e.message}")
                } else if (unread) {
                    // The old copy is what there is to read.
                    act(listOf(row), Kind.READ)
                }
            }
        }
    }

    /** With [findUnread], notes the messages that are unread now. They stay noted, and open, while the conversation is. */
    private suspend fun show(account: String, thread: JSONObject, findUnread: Boolean) {
        val messages = withContext(Dispatchers.Default) { parseMessages(account, thread) }
        val unread = if (findUnread) messages.filter { it.unread }.map { it.id } else emptyList()
        conversation.value = Conversation(messages, unread = conversation.value.unread + unread)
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

    /** A draft was saved or a mail sent: reads the lists again, and the conversation if it is the open one. */
    private fun mailChanged(account: String, thread: String?) {
        readLive()
        refresh()
        val row = opened.value?.takeIf { it.account == account && it.id == thread } ?: return
        viewModelScope.launch {
            try {
                fetchConversation(row) { if (opened.value?.key == row.key) show(account, it, findUnread = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {} // the next sync brings it
        }
    }

    /** Another app asked for a mail: a mailto: link, Share, or the Compose shortcut. */
    fun incoming(intent: Intent) {
        val asked = incomingMail(intent) ?: return
        viewModelScope.launch {
            val accounts = withContext(Dispatchers.IO) { dao.accountList() }
            if (accounts.isEmpty()) {
                message.value = "Add an account to write mail"
                return@launch
            }
            if (composer.writing.value != null) {
                message.value = "Finish the mail you are writing first"
                return@launch
            }
            composer.start(asked.draft.copy(account = accounts.singleOrNull()?.email))
            attach(asked.files)
        }
    }

    /** Attaches files picked on the phone to the mail being written. */
    fun attach(uris: List<Uri>) {
        val resolver = getApplication<Application>().contentResolver
        // Only what another app shares: a file: address could point into loft's own storage.
        uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.forEach { uri ->
            var name = "attachment"
            var type = ""
            try {
                type = resolver.getType(uri).orEmpty()
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
            } catch (_: Exception) {} // reading the file says what is wrong
            composer.attach(safeFilename(name), type.ifEmpty { "application/octet-stream" }) { resolver.openInputStream(uri) }
        }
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
        imagesOn.value = if (on) imagesOn.value + sender else imagesOn.value - sender
        prefs.edit { putStringSet(IMAGES_ON, imagesOn.value) }
    }

    private fun startOutside(intent: Intent, nothing: String) {
        try {
            getApplication<Application>().startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            message.value = nothing
        }
    }

    fun openLink(url: String) {
        if (openable(url)) startOutside(Intent(Intent.ACTION_VIEW, cleanUrl(url.trim()).toUri()), "No app opens this link")
    }

    /** Downloads an attachment and hands it to the app that opens its kind. */
    fun openAttachment(account: String, a: Attachment) {
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val name = safeFilename(a.filename)
                val data = decodeData(gmail.attachment(tokenFor(account), a.messageId, a.attachmentId))
                val file = withContext(Dispatchers.IO) {
                    val dir = File(app.cacheDir, "attachments/${safeFilename(a.messageId)}").apply { mkdirs() }
                    File(dir, name).apply { writeBytes(data) }
                }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                startOutside(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, typeOf(a)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "No app on this phone opens $name",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Could not open ${a.filename}: ${e.message}"
            }
        }
    }

    /** Senders often call everything octet-stream; the file name knows better. */
    private fun typeOf(a: Attachment): String {
        if (a.mimeType.isNotEmpty() && a.mimeType != "application/octet-stream") return a.mimeType
        val extension = safeFilename(a.filename).substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    /** Saves attachments to the phone's Downloads. Android numbers a name that is taken. */
    fun saveAttachments(account: String, attachments: List<Attachment>) {
        if (attachments.isEmpty()) return
        fun files(n: Int) = if (n == 1) "1 file" else "$n files"
        viewModelScope.launch {
            message.value = "Saving ${files(attachments.size)}…"
            var saved = 0
            try {
                attachments.forEach { a ->
                    val data = decodeData(gmail.attachment(tokenFor(account), a.messageId, a.attachmentId))
                    withContext(Dispatchers.IO) { saveToDownloads(safeFilename(a.filename), typeOf(a), data) }
                    saved++
                }
                message.value = "Saved ${if (saved == 1) safeFilename(attachments[0].filename) else files(saved)} to Downloads"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Saved $saved of ${files(attachments.size)}. ${attachments[saved].filename}: ${e.message}"
            }
        }
    }

    private fun saveToDownloads(name: String, type: String, data: ByteArray) {
        val resolver = getApplication<Application>().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, type)
            // Hidden from other apps until it is whole.
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no Downloads folder")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("can't write to Downloads")).use { it.write(data) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Accounts Google no longer lets loft read: they need signing in again. */
    val signedOut = MutableStateFlow<Set<String>>(emptySet())

    private suspend fun tokenFor(email: String): String =
        try {
            rawToken(email).also { signedOut.value -= email }
        } catch (e: NeedsConsent) {
            signedOut.value += email
            throw e
        }

    private suspend fun rawToken(email: String): String =
        testToken?.invoke(email) ?: suspendCancellableCoroutine { cont ->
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

    /**
     * Reads the inbox of every account into the cache, and the mailbox on screen. Called on open, every minute while
     * open, and on pull. A search is only made again when [pulled], so its results stay put while you go through them.
     */
    fun refresh(pulled: Boolean = false) {
        if (pulled || (place.value.search == null && reading?.isActive != true)) readLive()
        if (sync.value.first) return
        sync.value = sync.value.copy(first = true)
        viewModelScope.launch {
            var error: String? = null
            try {
                drain()
                composer.flush()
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
        dao.putThreads(gmail.threads(token, a.email, stale).filter { it.inbox })
        val gone = known.keys - stubs.map { it.id }.toSet() - busy
        gone.chunked(500).forEach { dao.dropThreads(a.email, it) }
        withContext(Dispatchers.IO) { bodies.keepOnly(a.email, stubs.map { it.id }.toSet()) }
    }

    /** The user approved an account in Google's picker: find its address and ask for a name. */
    fun authorized(token: String) {
        viewModelScope.launch {
            try {
                val email = gmail.profileEmail(token)
                val known = dao.accountList().firstOrNull { it.email.equals(email, ignoreCase = true) }
                if (known != null) {
                    // Adding an account again signs it in again.
                    signedOut.value -= known.email
                    message.value = "Signed in again as ${known.email}"
                    refresh(pulled = true)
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
            val added = AccountRow(p.email, name.trim().ifEmpty { p.suggestedName }, 0, (accounts.maxOfOrNull { it.position } ?: -1) + 1)
            dao.putAccounts(arranged(sections(accounts + added)))
            refresh()
        }
    }

    fun rename(email: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { dao.rename(email, name.trim()) }
    }

    /** Puts the account in a group, or in none when the name is empty. */
    fun group(email: String, group: String) {
        viewModelScope.launch { dao.putAccounts(withGroup(dao.accountList(), email, group)) }
    }

    fun renameGroup(group: String, to: String) {
        if (to.isBlank()) return
        viewModelScope.launch {
            dao.putAccounts(renamedGroup(dao.accountList(), group, to))
            val was = "g:$group"
            if (was in folded.value && group != to.trim()) {
                folded.value = folded.value - was + "g:${to.trim()}"
                prefs.edit { putStringSet(FOLDED, folded.value) }
            }
        }
    }

    fun moveAccount(email: String, by: Int) {
        viewModelScope.launch { dao.putAccounts(movedAccount(dao.accountList(), email, by)) }
    }

    fun moveGroup(group: String, by: Int) {
        viewModelScope.launch { dao.putAccounts(movedGroup(dao.accountList(), group, by)) }
    }

    /** Signs the account out of loft and deletes its cache. */
    fun remove(email: String) {
        if (place.value.mailbox.account == email || place.value.search?.account == email) select(AllInboxes)
        folded.value = folded.value - "a:$email" - "l:$email"
        prefs.edit { putStringSet(FOLDED, folded.value) }
        labels.value -= email
        signedOut.value -= email
        composer.forget(email)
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
