package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The queue of actions on their way to Gmail, which keeps their order. */
class Outbox(
    private val dao: LoftDao,
    private val gmail: GmailClient,
    private val tokens: Tokens,
    private val say: (String) -> Unit,
) {
    private var seq = System.currentTimeMillis()
    private val lock = Mutex()

    /** The newest batch of actions. A list read from Gmail is read again if this changes meanwhile. */
    val batch: Long
        get() = seq

    fun nextBatch(): Long = ++seq

    /** Ends the wait for Undo and sends what is queued. */
    suspend fun settle() {
        dao.hurry()
        drain()
    }

    /** Sends the queue to Gmail in order. What can't go for lack of network stays for the next try. */
    suspend fun drain() =
        lock.withLock {
            while (true) {
                val p = dao.nextReady(System.currentTimeMillis()) ?: break
                try {
                    gmail.perform(tokens.get(p.account), p.threadId, Kind.valueOf(p.kind), p.arg)
                    dao.done(p.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GmailException) {
                    // A refusal that will not change (the conversation is gone, say) is dropped; the rest waits.
                    if (e.code in 400..499 && e.code != 401 && e.code != 403 && e.code != 429) {
                        dao.done(p.id)
                        say("Gmail refused to ${p.kind.lowercase()} a conversation: ${e.message}")
                    } else {
                        break
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }
}
