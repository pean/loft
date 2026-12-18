package io.github.pean.loft

import android.accounts.Account
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val GMAIL_MODIFY = "https://www.googleapis.com/auth/gmail.modify"

/** Hues for the account chips, handed out in this order. */
private val HUES = listOf(25, 215, 140, 300, 190, 340)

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
            val hue = HUES[accounts.size % HUES.size]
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
