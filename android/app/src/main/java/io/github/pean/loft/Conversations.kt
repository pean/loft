package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Seconds between conversations fetched ahead, which stays well under Gmail's quota. */
private const val PREFETCH_EVERY = 3_000L

// Not "images_off": choices from before images were off by default are dropped on purpose.
private const val IMAGES_ON = "images_on"

/** The conversation on screen, and the copies of conversations kept on the phone. */
class Conversations(
    private val scope: CoroutineScope,
    private val dao: LoftDao,
    private val gmail: GmailClient,
    private val tokens: Tokens,
    private val bodies: Bodies,
    private val prefs: Prefs,
    /** Reading a conversation marks it read. */
    private val markRead: (ThreadRow) -> Unit,
) {
    /** The conversation on screen, as its row was when it was tapped. */
    val opened = MutableStateFlow<ThreadRow?>(null)
    val conversation = MutableStateFlow(Conversation())
    private var loading: Job? = null

    /** Senders whose remote images are allowed, by address. Everyone else's stay off. */
    val imagesOn = MutableStateFlow(prefs.strings(IMAGES_ON))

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

    fun setImages(sender: String, on: Boolean) {
        imagesOn.value = if (on) imagesOn.value + sender else imagesOn.value - sender
        prefs.putStrings(IMAGES_ON, imagesOn.value)
    }

    /**
     * Shows the conversation from the phone, then from Gmail if it has changed since. It counts as read once it shows:
     * not before, or Gmail's answer would no longer say which messages were unread.
     */
    fun load(row: ThreadRow) {
        loading?.cancel()
        loading = scope.launch {
            var unread = row.unread
            suspend fun showNow(thread: JSONObject) {
                show(row.account, thread, findUnread = row.unread)
                if (unread) markRead(row)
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
                fetch(row) { showNow(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (conversation.value.messages == null) {
                    conversation.value = Conversation(error = "Could not load the conversation: ${e.message}")
                } else if (unread) {
                    // The old copy is what there is to read.
                    markRead(row)
                }
            }
        }
    }

    /** A draft was saved or a mail sent in [thread]: reads it again, if it is the one on screen. */
    fun reload(account: String, thread: String?) {
        val row = opened.value?.takeIf { it.account == account && it.id == thread } ?: return
        scope.launch {
            try {
                fetch(row) { if (opened.value?.key == row.key) show(account, it, findUnread = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {} // the next sync brings it
        }
    }

    /** Fetches inbox conversations the phone doesn't have, newest first, until cancelled. */
    suspend fun prefetch() {
        val failed = mutableSetOf<String>()
        while (true) {
            delay(PREFETCH_EVERY)
            val rows = dao.threadList()
            val next = withContext(Dispatchers.IO) { rows.firstOrNull { it.key !in failed && !bodies.has(it.account, it.id) } } ?: continue
            try {
                fetch(next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Opening it tries again and says what went wrong.
                failed += next.key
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
    private suspend fun fetch(row: ThreadRow, onText: suspend (JSONObject) -> Unit = {}) {
        val token = tokens.get(row.account)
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
}
