package io.github.pean.loft

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Saves to Gmail's Drafts after this long without typing, like desktop. */
private const val AUTOSAVE_MS = 5_000L

/** The biggest message Gmail sends. */
private const val MAX_BYTES = 25L * 1024 * 1024

/** The mail being written. */
data class Writing(
    /** Tells one from the next, so a late answer can't land in the wrong mail. */
    val id: String,
    val draft: Draft,
    /** The draft as Gmail has it, or as it opened: closing without a change saves nothing. */
    val saved: Draft = draft,
    /** The account that holds [Draft.draftId], when it is not the one chosen now. */
    val savedIn: String? = null,
    val status: String = "",
    val sending: Boolean = false,
    /** Sending was tried and no clear answer came, so it may have gone. */
    val maybeSent: Boolean = false,
    /** Closing waits for an account to keep the draft in. */
    val askAccount: Boolean = false,
) {
    val changed: Boolean
        get() = draft.copy(draftId = null) != saved.copy(draftId = null) || (draft.draftId == null && saved.draftId != null)
}

private class TooBig : Exception("attachments are over Gmail's 25 MB")

private class MaybeSentException : IOException("the draft is gone, so it may have been sent. Look in Sent before you send it again")

/**
 * Writes and sends mail. A draft is saved to Gmail while you pause, when you leave the app and when you close it. If
 * Gmail can't be reached it is kept on the phone and saved at the next sync.
 */
class Composer(
    private val scope: CoroutineScope,
    private val gmail: GmailClient,
    private val token: suspend (String) -> String,
    /** Copies of attached files, for as long as a mail uses them. */
    private val files: File,
    private val load: () -> String?,
    private val persist: (String?) -> Unit,
    private val say: (String) -> Unit,
    /** A draft or a sent mail reached Gmail: the lists, and the conversation it is in, have changed. */
    private val onGmailChanged: (account: String, thread: String?) -> Unit,
) {
    val writing = MutableStateFlow<Writing?>(null)

    /** Closed without reaching Gmail, waiting for the next sync. */
    private var parked = listOf<Writing>()
    private val names = mutableMapOf<String, String>()
    private val lock = Mutex()

    /** Held while copies are deleted, and until a new one is on the mail. */
    private val fileLock = Mutex()
    private var autosave: Job? = null

    init {
        try {
            load()?.let { JSONObject(it) }?.let { j ->
                parked = j.getJSONArray("parked").objects().map(::read)
                writing.value = j.optJSONObject("open")?.let(::read)
            }
        } catch (_: Exception) {
            persist(null)
        }
    }

    private fun write(w: Writing) =
        JSONObject().put("draft", w.draft.toJson()).put("saved", w.saved.toJson()).put("savedIn", w.savedIn).put("maybeSent", w.maybeSent || w.sending)

    private fun read(j: JSONObject) =
        Writing(
            UUID.randomUUID().toString(), draftFromJson(j.getJSONObject("draft")), draftFromJson(j.getJSONObject("saved")),
            savedIn = if (j.has("savedIn")) j.getString("savedIn") else null, maybeSent = j.optBoolean("maybeSent"),
        )

    /** Keeps what is being written on the phone, in case Android ends the app. */
    private fun keep() {
        val open = writing.value
        if (open == null && parked.isEmpty()) persist(null)
        else persist(JSONObject().put("open", open?.let(::write)).put("parked", JSONArray(parked.map(::write))).toString())
    }

    /** Deletes the copies of files no mail uses any more. */
    private suspend fun sweep() =
        fileLock.withLock {
            val used = (parked + listOfNotNull(writing.value)).flatMap { w -> w.draft.files.map { it.copy } }.toSet()
            withContext(Dispatchers.IO) { files.listFiles()?.filter { it.name !in used }?.forEach { it.delete() } }
        }

    private fun change(id: String, to: (Writing) -> Writing) {
        writing.value?.takeIf { it.id == id }?.let { writing.value = to(it) }
    }

    fun start(draft: Draft) {
        if (writing.value != null) return
        writing.value = Writing(UUID.randomUUID().toString(), draft)
        keep()
    }

    /** Opens the draft in a conversation. */
    fun resume(account: String, thread: String) {
        if (writing.value != null) return
        parked.firstOrNull { it.draft.account == account && it.draft.threadId == thread }?.let {
            parked = parked - it
            writing.value = it
            keep()
            return
        }
        scope.launch {
            try {
                val d = gmail.draftIn(token(account), thread)
                if (d == null) say("No draft found in this conversation") else start(parseDraft(account, d))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not open the draft: ${e.message}")
            }
        }
    }

    fun edit(to: (Draft) -> Draft) {
        val w = writing.value ?: return
        if (w.sending) return
        val now = to(w.draft)
        if (now == w.draft) return
        writing.value = w.copy(draft = now, status = "")
        autosave?.cancel()
        autosave = scope.launch {
            delay(AUTOSAVE_MS)
            // Its own job, so that typing on doesn't cancel a save halfway.
            scope.launch { quietly { save(w.id) } }
        }
    }

    fun choose(account: String) {
        val w = writing.value ?: return
        if (w.draft.fixedAccount || w.sending) return
        val closing = w.askAccount
        if (w.draft.draftId != null && w.savedIn == null) writing.value = w.copy(savedIn = w.draft.account)
        change(w.id) { it.copy(askAccount = false) }
        edit { it.copy(account = account) }
        if (closing) close()
    }

    /** The question where to keep the draft was waved away: go on writing. */
    fun stay() {
        writing.value = writing.value?.copy(askAccount = false)
    }

    private suspend fun quietly(what: suspend () -> Unit) {
        try {
            what()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is MaybeSentException) say("Not saved: ${e.message}")
            writing.value = writing.value?.copy(status = "Not saved yet")
        }
    }

    /** Leaving the app: Android may end it any time from now. */
    fun leaving() {
        val w = writing.value ?: return
        keep()
        if (!w.sending) scope.launch { quietly { save(w.id) } }
    }

    /** Closes without saving. */
    fun discard() {
        autosave?.cancel()
        writing.value = null
        keep()
        scope.launch { sweep() }
    }

    /** Closes the composer, with the draft saved in Gmail or, without a connection, on the phone. */
    fun close() {
        val w = writing.value ?: return
        if (w.sending) return
        autosave?.cancel()
        if (w.draft.isEmpty || !w.changed) return discard()
        if (w.draft.account == null) {
            writing.value = w.copy(askAccount = true)
            return
        }
        scope.launch {
            try {
                save(w.id)
                if (writing.value?.id != w.id) return@launch
                discard()
                say("Saved to Drafts")
                onGmailChanged(w.draft.account, w.draft.threadId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val now = writing.value?.takeIf { it.id == w.id } ?: return@launch
                if (refused(e)) {
                    change(w.id) { it.copy(status = "Not saved") }
                    say("Could not save the draft: ${e.message}")
                } else {
                    parked = parked + now.copy(status = "")
                    writing.value = null
                    keep()
                    say("Kept on the phone. It goes to Drafts when Gmail can be reached")
                }
            }
        }
    }

    /** Whether trying again later would end the same way. */
    private fun refused(e: Exception) = e is TooBig || (e is GmailException && e.code in 400..499 && e.code != 401 && e.code != 429)

    /** Saves the drafts that are waiting on the phone. */
    suspend fun flush() {
        parked.forEach { w ->
            try {
                lock.withLock {
                    if (w !in parked) return@withLock
                    put(w)
                    parked = parked - w
                    keep()
                }
                sweep()
            } catch (e: CancellationException) {
                throw e
            } catch (e: MaybeSentException) {
                // Next time it is saved as a new draft.
                parked = parked.map { if (it == w) w.copy(draft = w.draft.copy(draftId = null), maybeSent = false) else it }
                keep()
                say("“${w.draft.subject}”: ${e.message}")
            } catch (e: Exception) {
                if (refused(e) && writing.value == null && w in parked) {
                    // Only you can fix this one: back to the composer.
                    parked = parked - w
                    writing.value = w
                    keep()
                    say("Could not save this draft: ${e.message}")
                }
            }
        }
    }

    /** The account is signed out: what waits to be saved in it goes too. */
    fun forget(account: String) {
        parked = parked.filter { it.draft.account != account }
        keep()
        scope.launch { sweep() }
    }

    /** Saves the mail that is open as it is now, if it has changed. One save at a time. */
    private suspend fun save(id: String) =
        lock.withLock {
            val w = writing.value?.takeIf { it.id == id } ?: return@withLock
            if (w.draft.account == null || w.draft.isEmpty || !w.changed) return@withLock
            if (!w.sending) change(id) { it.copy(status = "Saving…") }
            store(w, put(w))
        }

    /** Notes that Gmail has [w] as draft [draftId], under what may have been typed meanwhile. */
    private fun store(w: Writing, draftId: String) {
        change(w.id) {
            val same = it.draft == w.draft
            it.copy(
                draft = it.draft.copy(draftId = draftId),
                saved = w.draft.copy(draftId = draftId),
                savedIn = if (it.draft.account == w.draft.account) null else w.draft.account,
                status = if (it.sending) it.status else if (same) "Saved to Drafts" else "",
            )
        }
        keep()
    }

    /** Creates or replaces the draft in Gmail; gives its id. */
    private suspend fun put(w: Writing): String {
        val d = w.draft
        val account = d.account!!
        val t = token(account)
        val name = names[account] ?: try {
            gmail.sendAsName(t, account).also { names[account] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "" // mail without a name still goes
        }
        if (d.files.sumOf { it.size } > MAX_BYTES) throw TooBig()
        val attached = d.files.map { f ->
            val copy = File(files, f.copy)
            if (f.gmail != null && !copy.exists()) {
                // Kept, because a saved draft replaces the one these came from.
                keepCopy(copy, decodeData(gmail.attachment(t, f.gmail.messageId, f.gmail.attachmentId)).inputStream())
            }
            MailFile(f.name, f.type.ifEmpty { "application/octet-stream" }, withContext(Dispatchers.IO) { copy.readBytes() })
        }
        val raw = withContext(Dispatchers.Default) {
            buildMail(Outgoing(account, name, dateHeader(Instant.now()), d, renderMarkdown(d.text), attached), "loft" + UUID.randomUUID().toString().replace("-", ""))
        }
        val moved = w.savedIn != null && w.savedIn != account
        val id = try {
            gmail.saveDraft(t, d.draftId.takeIf { !moved }, raw, d.threadId)
        } catch (e: GmailException) {
            if (e.code != 404 || d.draftId == null) throw e
            if (w.maybeSent) {
                change(w.id) { it.copy(draft = it.draft.copy(draftId = null), maybeSent = false) }
                throw MaybeSentException()
            }
            // Deleted somewhere else, while it was open here.
            gmail.saveDraft(t, null, raw, d.threadId)
        }
        if (moved && d.draftId != null) {
            try {
                gmail.deleteDraft(token(w.savedIn), d.draftId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {} // a leftover in the other account's Drafts
        }
        return id
    }

    fun send() {
        val w = writing.value ?: return
        if (w.sending) return
        val account = w.draft.account ?: return say("Choose the account that sends it")
        addressProblem(w.draft)?.let { return say(it) }
        autosave?.cancel()
        writing.value = w.copy(sending = true, status = "Sending…")
        scope.launch {
            var asked = false
            try {
                // An unchanged forward or reply has no draft in Gmail yet.
                lock.withLock {
                    val now = writing.value!!
                    if (now.changed || now.draft.draftId == null) store(now, put(now))
                }
                asked = true
                keep()
                gmail.sendDraft(token(account), writing.value!!.draft.draftId!!)
                discard()
                say("Sent “${w.draft.subject.ifBlank { "(no subject)" }}”")
                onGmailChanged(account, w.draft.threadId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The draft is gone from Gmail: sent by a try that got no answer, or deleted somewhere else.
                val gone = asked && e is GmailException && e.code == 404
                val before = writing.value?.maybeSent == true
                change(w.id) {
                    it.copy(
                        draft = if (gone) it.draft.copy(draftId = null) else it.draft,
                        sending = false,
                        status = "Not sent",
                        maybeSent = (asked && !refused(e)) || (it.maybeSent && !gone),
                    )
                }
                keep()
                say(
                    when {
                        gone && before -> "Not sent: ${MaybeSentException().message}"
                        gone -> "Not sent: the draft was deleted from Gmail. Send again to send it anyway"
                        writing.value?.maybeSent == true -> "No answer from Gmail, so this may have been sent: ${e.message}"
                        else -> "Not sent: ${e.message}"
                    },
                )
            }
        }
    }

    /** Attaches a file: [open] gives its contents, which are copied so the mail can still be saved later. */
    fun attach(name: String, type: String, open: () -> InputStream?) {
        val id = writing.value?.id ?: return
        scope.launch {
            try {
                fileLock.withLock {
                    val copy = File(files, UUID.randomUUID().toString())
                    keepCopy(copy, withContext(Dispatchers.IO) { open() } ?: throw IOException("it can't be read"))
                    val w = writing.value?.takeIf { it.id == id && !it.sending } ?: return@withLock
                    if (w.draft.files.sumOf { it.size } + copy.length() > MAX_BYTES) throw TooBig()
                    edit { it.copy(files = it.files + DraftFile(name, type, copy.length(), copy.name)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not attach $name: ${e.message}")
            }
        }
    }

    private suspend fun keepCopy(to: File, from: InputStream) =
        withContext(Dispatchers.IO) {
            files.mkdirs()
            val part = File(files, to.name + ".part")
            from.use { source -> part.outputStream().use { source.copyTo(it) } }
            if (!part.renameTo(to)) throw IOException("no room for a copy")
        }
}
