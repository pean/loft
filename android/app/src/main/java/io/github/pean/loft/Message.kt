package io.github.pean.loft

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

// A full Gmail thread (format=full) turned into what the conversation shows.
// The rules are the desktop app's, in src-tauri/src/message.rs.

data class Attachment(val messageId: String, val attachmentId: String, val filename: String, val mimeType: String, val size: Long)

data class Message(
    val id: String,
    /** Display name, or "me" for mail you sent. */
    val from: String,
    /** Lowercased address: what the images choice is remembered by. */
    val fromEmail: String,
    /** Names from To and Cc. */
    val to: String,
    val dateMs: Long,
    val snippet: String,
    val text: String?,
    /** The HTML as it came, with its inline images in place. Never show it without [mailDocument]. */
    val html: String?,
    val attachments: List<Attachment>,
    /** Why the sender may not be who they say, from Gmail's own checks. */
    val authWarning: String?,
    val unread: Boolean = false,
    val reply: ReplyHeaders = ReplyHeaders(),
)

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

internal fun JSONObject.header(name: String): String? =
    optJSONArray("headers").objects().firstOrNull { it.getString("name").equals(name, ignoreCase = true) }?.getString("value")

private fun JSONObject.contentId(): String? =
    (header("Content-ID") ?: header("X-Attachment-Id"))?.trim()?.trim('<', '>')?.ifEmpty { null }

private fun JSONObject.data(): String? = optJSONObject("body")?.optString("data")?.ifEmpty { null }

private fun JSONObject.attachmentId(): String? = optJSONObject("body")?.optString("attachmentId")?.ifEmpty { null }

/** Every part that isn't a multipart container, in order. */
private fun leaves(part: JSONObject): List<JSONObject> =
    if (part.optString("mimeType").startsWith("multipart/")) part.optJSONArray("parts").objects().flatMap(::leaves) else listOf(part)

fun decodeData(data: String): ByteArray =
    try {
        Base64.getUrlDecoder().decode(data)
    } catch (_: IllegalArgumentException) {
        ByteArray(0)
    }

/** Text in its charset. Valid UTF-8 is taken as UTF-8 first: Gmail has often converted it, whatever the header says. */
private fun decodeText(bytes: ByteArray, contentType: String?): String {
    try {
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        val name = contentType?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
        val charset = try {
            Charset.forName(name!!.substringAfter('=').trim().trim('"'))
        } catch (_: Exception) {
            Charset.forName("windows-1252")
        }
        return String(bytes, charset)
    }
}

/** `"Anna Lind" <Anna@x.se>` gives anna@x.se. */
fun address(from: String): String {
    val start = from.lastIndexOf('<')
    val end = from.lastIndexOf('>')
    return (if (start in 0 until end) from.substring(start + 1, end) else from).trim().lowercase()
}

/** Splits an address list on commas outside quotes and angle brackets; what you type may use [semicolons] too. */
fun splitAddresses(list: String, semicolons: Boolean = false): List<String> {
    val out = mutableListOf(StringBuilder())
    var quoted = false
    var angle = false
    for (c in list) {
        when (c) {
            '"' -> quoted = !quoted
            '<' -> angle = true
            '>' -> angle = false
        }
        if ((c == ',' || (semicolons && c == ';')) && !quoted && !angle) out += StringBuilder() else out.last().append(c)
    }
    return out.map { it.toString().trim() }.filter { it.isNotEmpty() }
}

/**
 * A warning when Gmail's sender checks failed. Only the topmost Authentication-Results counts, and only
 * Gmail's: a sender can write any header they like below it.
 */
fun authWarning(results: String?): String? {
    val parts = results?.split(';')?.map { it.trim() } ?: return null
    if (!parts.first().equals("mx.google.com", ignoreCase = true)) return null
    fun result(method: String) =
        parts.drop(1).firstOrNull { it.substringBefore('=').trim().equals(method, ignoreCase = true) && '=' in it }
            ?.substringAfter('=')?.trim()?.split(Regex("\\s+"))?.first()?.lowercase()
    if (result("dmarc") == "fail") return "This sender failed DMARC: their domain says it didn't send this mail."
    if (result("spf") in setOf("fail", "softfail") && result("dkim") != "pass") {
        return "This sender failed Gmail's checks (SPF and DKIM): it may not be who it says."
    }
    return null
}

internal fun parseMessage(account: String, message: JSONObject): Message {
    val payload = message.optJSONObject("payload") ?: JSONObject()
    val id = message.getString("id")
    val labels = message.optJSONArray("labelIds")?.let { l -> (0 until l.length()).map { l.getString(it) } }.orEmpty()
    var text: String? = null
    var html: String? = null
    val attachments = mutableListOf<Attachment>()
    val parts = leaves(payload)
    for (p in parts) {
        val mime = p.optString("mimeType")
        val filename = p.optString("filename")
        if (filename.isNotEmpty() || p.header("Content-Disposition")?.trim()?.startsWith("attachment", ignoreCase = true) == true) {
            p.attachmentId()?.let {
                attachments += Attachment(id, it, filename.ifEmpty { "attachment" }, mime, p.getJSONObject("body").optLong("size"))
            }
            continue
        }
        val data = p.data() ?: continue
        if (mime == "text/html" && html == null) html = decodeText(decodeData(data), p.header("Content-Type"))
        if (mime == "text/plain" && text == null) text = decodeText(decodeData(data), p.header("Content-Type"))
    }
    for (p in parts) {
        val cid = p.contentId() ?: continue
        val data = p.data() ?: continue
        if (p.optString("mimeType").startsWith("image/")) {
            html = html?.replace("cid:$cid", "data:${p.optString("mimeType")};base64,${Base64.getEncoder().encodeToString(decodeData(data))}")
        }
    }
    val from = payload.header("From").orEmpty()
    val to = listOfNotNull(payload.header("To"), payload.header("Cc")).flatMap(::splitAddresses)
    return Message(
        id = id,
        from = if ("SENT" in labels) "me" else senderName(from, account),
        fromEmail = address(from),
        to = to.joinToString(", ") { senderName(it, account) },
        dateMs = message.optString("internalDate").toLongOrNull() ?: 0L,
        snippet = unescapeHtml(message.optString("snippet")),
        text = text,
        html = html,
        attachments = attachments,
        authWarning = authWarning(payload.header("Authentication-Results")),
        unread = "UNREAD" in labels,
        reply = ReplyHeaders(
            from = from,
            to = payload.header("To").orEmpty(),
            cc = payload.header("Cc").orEmpty(),
            replyTo = payload.header("Reply-To").orEmpty(),
            messageId = payload.header("Message-ID").orEmpty(),
            references = payload.header("References").orEmpty(),
            subject = payload.header("Subject").orEmpty(),
        ),
    )
}

/** The conversation's messages, oldest first, without drafts. */
fun parseMessages(account: String, thread: JSONObject): List<Message> =
    thread.optJSONArray("messages").objects()
        .filter { m -> m.optJSONArray("labelIds")?.let { l -> (0 until l.length()).none { l.getString(it) == "DRAFT" } } ?: true }
        .map { parseMessage(account, it) }

/** An image the HTML shows through cid: that Gmail left out of its answer. */
class MissingImage(val messageId: String, val attachmentId: String, private val part: JSONObject) {
    /** Puts the image into the thread's JSON, where [parseMessages] finds it. */
    fun fill(data: String) {
        part.getJSONObject("body").put("data", data)
    }
}

fun missingImages(thread: JSONObject): List<MissingImage> =
    thread.optJSONArray("messages").objects().flatMap { m ->
        leaves(m.optJSONObject("payload") ?: JSONObject())
            .filter { it.optString("mimeType").startsWith("image/") && it.contentId() != null && it.data() == null }
            .mapNotNull { p -> p.attachmentId()?.let { MissingImage(m.getString("id"), it, p) } }
    }

/** A file name safe to write: no folders, no hidden files. */
fun safeFilename(name: String): String =
    name.substringAfterLast('/').substringAfterLast('\\')
        .map { if (it.isISOControl() || it == ':') '_' else it }.joinToString("")
        .trim().trimStart('.').ifEmpty { "attachment" }
