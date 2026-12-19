package io.github.pean.loft

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class GmailException(val code: Int, message: String) : IOException(message)

/** An inbox thread as the list call reports it: enough to know if the cached copy is stale. */
data class ThreadStub(val id: String, val historyId: String)

fun parseThreadList(json: String): List<ThreadStub> {
    val threads = JSONObject(json).optJSONArray("threads") ?: return emptyList()
    return (0 until threads.length()).map {
        val t = threads.getJSONObject(it)
        ThreadStub(t.getString("id"), t.optString("historyId"))
    }
}

/** A threads.get (format=metadata) answer as one inbox row. */
fun parseThread(account: String, json: String): ThreadRow {
    val thread = JSONObject(json)
    val messages = thread.getJSONArray("messages")
    fun header(message: JSONObject, name: String): String {
        val headers = message.optJSONObject("payload")?.optJSONArray("headers") ?: return ""
        for (i in 0 until headers.length()) {
            val h = headers.getJSONObject(i)
            if (h.getString("name").equals(name, ignoreCase = true)) return h.getString("value")
        }
        return ""
    }
    val first = messages.getJSONObject(0)
    val last = messages.getJSONObject(messages.length() - 1)
    val labels = (0 until messages.length()).flatMap { i ->
        val l = messages.getJSONObject(i).optJSONArray("labelIds")
        if (l == null) emptyList() else (0 until l.length()).map { l.getString(it) }
    }
    return ThreadRow(
        account = account,
        id = thread.getString("id"),
        historyId = thread.optString("historyId"),
        sender = senderName(header(last, "From"), account),
        subject = header(first, "Subject").ifBlank { "(no subject)" },
        snippet = unescapeHtml(last.optString("snippet")),
        dateMs = last.optString("internalDate").toLongOrNull() ?: 0L,
        count = messages.length(),
        unread = "UNREAD" in labels,
        starred = "STARRED" in labels,
    )
}

/** Gmail snippets arrive HTML-escaped. */
fun unescapeHtml(s: String): String =
    s.replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

class GmailClient(private val http: OkHttpClient = OkHttpClient()) {
    private val base = "https://gmail.googleapis.com/gmail/v1/users/me"

    private suspend fun get(token: String, url: String): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            http.newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) throw GmailException(response.code, "Gmail answered ${response.code}")
                body
            }
        }

    suspend fun profileEmail(token: String): String =
        JSONObject(get(token, "$base/profile")).getString("emailAddress")

    suspend fun inbox(token: String): List<ThreadStub> =
        parseThreadList(get(token, "$base/threads?labelIds=INBOX&maxResults=50"))

    /** A whole conversation, as Gmail sends it. */
    suspend fun fullThread(token: String, id: String): JSONObject = JSONObject(get(token, "$base/threads/$id?format=full"))

    /** An attachment's bytes, still in Gmail's base64url. */
    suspend fun attachment(token: String, messageId: String, attachmentId: String): String =
        JSONObject(get(token, "$base/messages/$messageId/attachments/$attachmentId")).getString("data")

    /** Fetches the given threads, a few at a time. A thread that is gone by now is left out. */
    suspend fun threads(token: String, account: String, ids: List<String>): List<ThreadRow> = coroutineScope {
        val gate = Semaphore(6)
        ids.map { id ->
            async {
                gate.withPermit {
                    try {
                        val url = "$base/threads/$id?format=metadata&metadataHeaders=From&metadataHeaders=Subject"
                        parseThread(account, get(token, url))
                    } catch (e: GmailException) {
                        if (e.code == 404) null else throw e
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }
}
