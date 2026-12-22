package io.github.pean.loft

import java.io.FilterOutputStream
import java.io.IOException
import java.time.Duration
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okio.BufferedSink
import org.json.JSONArray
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

/** One answer to a list call, and whether Gmail has more. */
data class ThreadPage(val stubs: List<ThreadStub>, val more: Boolean)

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
    fun labelsOf(message: JSONObject): List<String> =
        message.optJSONArray("labelIds")?.let { l -> (0 until l.length()).map { l.getString(it) } }.orEmpty()
    val all = (0 until messages.length()).map { messages.getJSONObject(it) }
    // Drafts are part of the thread but not of the conversation you read, like on desktop.
    val sent = all.filter { "DRAFT" !in labelsOf(it) }
    val first = sent.firstOrNull() ?: all.last()
    val last = sent.lastOrNull() ?: all.last()
    val labels = sent.flatMap(::labelsOf)
    return ThreadRow(
        account = account,
        id = thread.getString("id"),
        historyId = thread.optString("historyId"),
        sender = senderName(header(last, "From"), account),
        subject = header(first, "Subject").ifBlank { "(no subject)" },
        snippet = unescapeHtml(last.optString("snippet")),
        dateMs = last.optString("internalDate").toLongOrNull() ?: 0L,
        count = maxOf(sent.size, 1),
        unread = "UNREAD" in labels,
        starred = "STARRED" in labels,
        inbox = "INBOX" in labels,
        draft = sent.size < all.size,
    )
}

/** Gmail snippets arrive HTML-escaped. */
fun unescapeHtml(s: String): String =
    s.replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

/** The JSON around a message, written as it is sent: a mail with big attachments would not fit in memory as text. */
private class MailBody(private val raw: ByteArray, private val threadId: String?) : RequestBody() {
    override fun contentType(): MediaType = "application/json".toMediaType()

    override fun writeTo(sink: BufferedSink) {
        val thread = if (threadId == null) "" else "\"threadId\":${JSONObject.quote(threadId)},"
        sink.writeUtf8("{\"message\":{$thread\"raw\":\"")
        // Closing the encoder writes its last bytes; the sink stays open for the rest.
        val open = object : FilterOutputStream(sink.outputStream()) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

            override fun close() = flush()
        }
        Base64.getUrlEncoder().withoutPadding().wrap(open).use { it.write(raw) }
        sink.writeUtf8("\"}}")
    }
}

class GmailClient(private val http: OkHttpClient = OkHttpClient()) {
    private val base = "https://gmail.googleapis.com/gmail/v1/users/me"

    /** Waits longer, for mail with attachments. */
    private val mailHttp = http.newBuilder().readTimeout(Duration.ofSeconds(60)).writeTimeout(Duration.ofSeconds(60)).build()

    /** Never tries again by itself: the first try may have sent the mail. */
    private val sendHttp = mailHttp.newBuilder().retryOnConnectionFailure(false).build()

    private suspend fun call(request: Request, http: OkHttpClient = this.http): String =
        withContext(Dispatchers.IO) {
            http.newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) throw GmailException(response.code, "Gmail answered ${response.code}")
                body
            }
        }

    private suspend fun get(token: String, url: String): String =
        call(Request.Builder().url(url).header("Authorization", "Bearer $token").build())

    private suspend fun post(token: String, url: String, json: String = "{}"): String =
        call(Request.Builder().url(url).header("Authorization", "Bearer $token").post(json.toRequestBody("application/json".toMediaType())).build())

    /** Your name for mail from [account], as set in Gmail. Empty when there is none. */
    suspend fun sendAsName(token: String, account: String): String =
        JSONObject(get(token, "$base/settings/sendAs")).optJSONArray("sendAs").objects()
            .firstOrNull { it.optString("sendAsEmail").equals(account, ignoreCase = true) }?.optString("displayName").orEmpty()

    /** Creates the draft, or replaces the one called [id]. Gives its id. */
    suspend fun saveDraft(token: String, id: String?, raw: ByteArray, threadId: String?): String {
        val request = Request.Builder().url(if (id == null) "$base/drafts" else "$base/drafts/$id").header("Authorization", "Bearer $token")
        val body = MailBody(raw, threadId)
        return JSONObject(call((if (id == null) request.post(body) else request.put(body)).build(), mailHttp)).getString("id")
    }

    suspend fun sendDraft(token: String, id: String) {
        val body = JSONObject().put("id", id).toString().toRequestBody("application/json".toMediaType())
        call(Request.Builder().url("$base/drafts/send").header("Authorization", "Bearer $token").post(body).build(), sendHttp)
    }

    suspend fun deleteDraft(token: String, id: String) {
        call(Request.Builder().url("$base/drafts/$id").header("Authorization", "Bearer $token").delete().build())
    }

    /** The draft in a conversation, whole. Null when it has none. */
    suspend fun draftIn(token: String, threadId: String): JSONObject? {
        val id = JSONObject(get(token, "$base/drafts?maxResults=500")).optJSONArray("drafts").objects()
            .firstOrNull { it.optJSONObject("message")?.optString("threadId") == threadId }?.getString("id") ?: return null
        return JSONObject(get(token, "$base/drafts/$id?format=full"))
    }

    /** Does a triage action to a whole conversation. */
    suspend fun perform(token: String, threadId: String, kind: Kind, arg: String) {
        val thread = "$base/threads/$threadId"
        when (kind) {
            Kind.TRASH, Kind.DISCARD -> post(token, "$thread/trash")
            Kind.RESTORE -> post(token, "$thread/untrash")
            Kind.UNTRASH -> {
                post(token, "$thread/untrash")
                modify(token, thread, kind.change(arg))
            }
            else -> modify(token, thread, kind.change(arg))
        }
    }

    private suspend fun modify(token: String, thread: String, change: LabelChange) {
        val json = JSONObject().put("addLabelIds", JSONArray(change.add)).put("removeLabelIds", JSONArray(change.remove))
        post(token, "$thread/modify", json.toString())
    }

    /** The account's own labels, by name. */
    suspend fun labels(token: String): List<Label> {
        val all = JSONObject(get(token, "$base/labels")).optJSONArray("labels") ?: return emptyList()
        return (0 until all.length()).map { all.getJSONObject(it) }
            .filter { it.optString("type") == "user" }
            .map { Label(it.getString("id"), it.getString("name")) }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun createLabel(token: String, name: String): Label {
        val made = JSONObject(post(token, "$base/labels", JSONObject().put("name", name).toString()))
        return Label(made.getString("id"), made.getString("name"))
    }

    suspend fun profileEmail(token: String): String =
        JSONObject(get(token, "$base/profile")).getString("emailAddress")

    suspend fun inbox(token: String): List<ThreadStub> =
        parseThreadList(get(token, "$base/threads?labelIds=INBOX&maxResults=50"))

    /** The newest conversations in [place], from one account. */
    suspend fun list(token: String, place: Place, max: Int): ThreadPage {
        val url = "$base/threads".toHttpUrl().newBuilder().addQueryParameter("maxResults", "$max")
        val label = place.mailbox.label
        when {
            place.search != null -> url.addQueryParameter("q", place.search.query)
            label == ARCHIVE -> url.addQueryParameter("q", ARCHIVE_QUERY)
            else -> {
                url.addQueryParameter("labelIds", label)
                // Gmail leaves the trash out of lists unless asked.
                if (label == TRASH) url.addQueryParameter("includeSpamTrash", "true")
            }
        }
        val json = get(token, url.build().toString())
        return ThreadPage(parseThreadList(json), JSONObject(json).has("nextPageToken"))
    }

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
