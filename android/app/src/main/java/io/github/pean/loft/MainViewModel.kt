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

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val db = Room.databaseBuilder(app, LoftDb::class.java, "loft.db").build()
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
        val stale = stubs.filter { known[it.id] != it.historyId }.map { it.id }
        dao.putThreads(gmail.threads(token, a.email, stale))
        val gone = known.keys - stubs.map { it.id }.toSet()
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
