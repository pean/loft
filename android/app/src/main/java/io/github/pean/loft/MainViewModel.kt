package io.github.pean.loft

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FOLDED = "folded"

private const val WRITING = "writing"

/** An account that was approved but is not saved until it has a name. */
data class PendingAccount(val email: String, val suggestedName: String)

/**
 * What the screens talk to. The work is in [mailboxes], [conversations], [triage], [labels], [files] and [composer];
 * this holds them together, and the accounts.
 */
class MainViewModel
@JvmOverloads
constructor(
    app: Application,
    private val gmail: GmailClient = GmailClient(),
    /** Stands in for Google's sign-in in tests. */
    testToken: ((String) -> String)? = null,
) : AndroidViewModel(app) {
    private val db = openDb(app)
    private val dao = db.dao()
    private val bodies = Bodies(File(app.filesDir, "conversations"))
    private val prefs = Prefs(app.getSharedPreferences("loft", Context.MODE_PRIVATE))
    private val tokens = Tokens(app, testToken)

    val message = MutableStateFlow<String?>(null)
    private val say: (String) -> Unit = { message.value = it }

    private val outbox = Outbox(dao, gmail, tokens, say)

    val composer = Composer(
        viewModelScope, gmail, tokens::get, File(app.filesDir, "writing"),
        load = { prefs.string(WRITING) },
        persist = { prefs.putString(WRITING, it) },
        say = say,
        onGmailChanged = ::mailChanged,
    )

    private val snoozes = Snoozes(gmail, tokens)

    val mailboxes = Mailboxes(viewModelScope, dao, gmail, tokens, outbox, bodies, snoozes, beforeSync = {
        outbox.drain()
        composer.flush()
    })
    val conversations: Conversations = Conversations(viewModelScope, dao, gmail, tokens, bodies, prefs, markRead = { triage.act(listOf(it), Kind.READ) })
    val labels = Labels(viewModelScope, dao, gmail, tokens, prefs)
    val flyover = Flyover(conversations)
    val triage: Triage = Triage(viewModelScope, dao, outbox, mailboxes, conversations, labels, snoozes, say, undone = flyover::undone)
    val files = AttachmentFiles(app, viewModelScope, gmail, tokens, say)

    val pending = MutableStateFlow<PendingAccount?>(null)

    /** Accounts Google no longer lets loft read: they need signing in again. */
    val signedOut = tokens.signedOut

    /** Folded sections of the drawer, by "a:<email>" and "l:<email>" like on desktop. Kept between launches. */
    val folded = MutableStateFlow(prefs.strings(FOLDED))

    fun fold(section: String) {
        folded.value = if (section in folded.value) folded.value - section else folded.value + section
        prefs.putStrings(FOLDED, folded.value)
    }

    /** A draft was saved or a mail sent: reads the lists again, and the conversation if it is the open one. */
    private fun mailChanged(account: String, thread: String?) {
        mailboxes.readLive()
        mailboxes.refresh()
        conversations.reload(account, thread)
    }

    /** Another app asked for a mail: a mailto: link, Share, or the Compose shortcut. */
    fun incoming(intent: Intent) {
        val asked = incomingMail(intent) ?: return
        viewModelScope.launch {
            val accounts = withContext(Dispatchers.IO) { dao.accountList() }
            if (accounts.isEmpty()) {
                say("Add an account to write mail")
                return@launch
            }
            if (composer.writing.value != null) {
                say("Finish the mail you are writing first")
                return@launch
            }
            composer.start(asked.draft.copy(account = accounts.singleOrNull()?.email))
            attach(asked.files)
        }
    }

    fun attach(uris: List<Uri>) = files.attach(uris, composer)

    /** The user approved an account in Google's picker: find its address and ask for a name. */
    fun authorized(token: String) {
        viewModelScope.launch {
            try {
                val email = gmail.profileEmail(token)
                val known = dao.accountList().firstOrNull { it.email.equals(email, ignoreCase = true) }
                if (known != null) {
                    // Adding an account again signs it in again.
                    tokens.forget(known.email)
                    say("Signed in again as ${known.email}")
                    mailboxes.refresh(pulled = true)
                } else {
                    pending.value = PendingAccount(email, suggestedName(email))
                }
            } catch (e: Exception) {
                say("Could not add the account: ${e.message}")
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
            mailboxes.refresh()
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
            // The group's own mailbox follows its new name.
            val at = mailboxes.place.value
            if (at.mailbox.group == group && at.search == null) {
                mailboxes.select(
                    when (at.mailbox.label) {
                        STARRED -> groupStarred(to.trim())
                        SNOOZED -> groupSnoozed(to.trim())
                        else -> groupInbox(to.trim())
                    },
                )
            }
            val was = "g:$group"
            if (was in folded.value && group != to.trim()) {
                folded.value = folded.value - was + "g:${to.trim()}"
                prefs.putStrings(FOLDED, folded.value)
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
        val at = mailboxes.place.value
        if (at.mailbox.account == email || at.search?.account == email) mailboxes.select(AllInboxes)
        folded.value = folded.value - "a:$email" - "l:$email"
        prefs.putStrings(FOLDED, folded.value)
        labels.forget(email)
        tokens.forget(email)
        composer.forget(email)
        viewModelScope.launch {
            dao.deleteThreads(email)
            dao.deletePending(email)
            dao.deleteAccount(email)
            withContext(Dispatchers.IO) { bodies.deleteAccount(email) }
            tokens.revoke(email)
        }
    }

    fun messageShown() {
        message.value = null
    }
}
