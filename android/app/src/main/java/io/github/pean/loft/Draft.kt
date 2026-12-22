package io.github.pean.loft

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

// Starting points for the composer: new mail, reply to all, forward. The rules are the desktop app's, in src/compose.ts.

/** A file on a mail being written: one in Gmail (forwarded, or already in the draft), or one picked on the phone. */
data class DraftFile(
    val name: String,
    val type: String,
    val size: Long,
    /** Its copy in the app's storage. One from Gmail gets there when it is first needed. */
    val copy: String,
    val gmail: Attachment? = null,
)

data class Draft(
    /** Null until you choose who sends it. */
    val account: String?,
    val draftId: String? = null,
    val threadId: String? = null,
    val to: String = "",
    val cc: String = "",
    val subject: String = "",
    /** Markdown. */
    val text: String = "",
    val inReplyTo: String = "",
    val references: String = "",
    val files: List<DraftFile> = emptyList(),
) {
    /** Nothing worth keeping in Drafts. */
    val isEmpty: Boolean
        get() = draftId == null && listOf(to, cc, subject, text).all { it.isBlank() } && files.isEmpty()

    /** A reply or forward goes from the account the mail came to. */
    val fixedAccount: Boolean
        get() = threadId != null || files.any { it.gmail != null }
}

/** The headers a reply or forward needs, as they came. */
data class ReplyHeaders(
    val from: String = "",
    val to: String = "",
    val cc: String = "",
    val replyTo: String = "",
    val messageId: String = "",
    val references: String = "",
    val subject: String = "",
)

fun fromGmail(a: Attachment): DraftFile =
    DraftFile(a.filename, a.mimeType, a.size, java.util.UUID.nameUUIDFromBytes("${a.messageId}/${a.attachmentId}".toByteArray()).toString(), a)

/** A date that still reads right once the mail is sent: "Wed, 17 Dec 2026 at 11:45". */
fun quoteDate(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofPattern("EEE, d MMM yyyy 'at' HH:mm", Locale.ENGLISH).format(Instant.ofEpochMilli(ms).atZone(zone))

private fun prefixed(subject: String, prefix: String, has: Regex) = if (has.containsMatchIn(subject)) subject else "$prefix: $subject"

/** The text of a message, for quoting. */
fun plainText(m: Message): String {
    m.text?.let { return it.replace("\r\n", "\n").trim() }
    m.html?.let { html ->
        val broken = html.replace(Regex("""\s*\n\s*"""), " ")
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</(p|div|tr|li|h\d)>""", RegexOption.IGNORE_CASE), "$0\n")
        return Jsoup.parse(broken).body().wholeText().lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }
    return m.snippet
}

/** Reply to everyone: the sender (or Reply-To) on To, everyone else on Cc, never you. */
fun replyDraft(account: String, thread: String, subject: String, m: Message, me: List<String>): Draft {
    val mine = me.map { it.lowercase() }.toSet()
    val fromMe = address(m.reply.from) in mine
    val to = if (fromMe) splitAddresses(m.reply.to) else splitAddresses(m.reply.replyTo.ifBlank { m.reply.from })
    val seen = (to.map(::address) + mine).toMutableSet()
    val cc = ((if (fromMe) emptyList() else splitAddresses(m.reply.to)) + splitAddresses(m.reply.cc)).filter { seen.add(address(it)) }
    // "me" would mean the wrong person to those who read it.
    val from = if (m.from == "me") senderName(m.reply.from, "") else m.from
    val quote = plainText(m).lines().joinToString("\n") { if (it.isEmpty()) ">" else "> $it" }
    return Draft(
        account,
        threadId = thread,
        to = to.filter { fromMe || address(it) !in mine }.joinToString(", "),
        cc = cc.joinToString(", "),
        subject = prefixed(m.reply.subject.ifBlank { subject }, "Re", Regex("""^\s*re\s*:""", RegexOption.IGNORE_CASE)),
        text = "\n\nOn ${quoteDate(m.dateMs)}, $from wrote:\n$quote\n",
        inReplyTo = m.reply.messageId,
        references = m.reply.references,
    )
}

fun forwardDraft(account: String, subject: String, m: Message): Draft {
    val was = m.reply.subject.ifBlank { subject }
    val head = listOfNotNull(
        "---------- Forwarded message ----------",
        "From: ${m.reply.from}",
        "Date: ${quoteDate(m.dateMs)}",
        "Subject: $was",
        "To: ${m.reply.to}",
        m.reply.cc.ifBlank { null }?.let { "Cc: $it" },
    )
    return Draft(
        account,
        subject = prefixed(was, "Fwd", Regex("""^\s*(fwd?|vb)\s*:""", RegexOption.IGNORE_CASE)),
        text = "\n\n${head.joinToString("\n")}\n\n${plainText(m)}\n",
        files = m.attachments.map(::fromGmail),
    )
}

/** A draft as Gmail keeps it (drafts.get, format=full), to keep writing it. */
fun parseDraft(account: String, json: JSONObject): Draft {
    val message = json.getJSONObject("message")
    val m = parseMessage(account, message)
    val payload = message.optJSONObject("payload") ?: JSONObject()
    return Draft(
        account,
        draftId = json.getString("id"),
        threadId = message.getString("threadId"),
        to = m.reply.to,
        cc = m.reply.cc,
        subject = m.reply.subject,
        // One written elsewhere may only have HTML.
        text = m.text?.replace("\r\n", "\n")?.removeSuffix("\n") ?: plainText(m),
        inReplyTo = payload.header("In-Reply-To").orEmpty(),
        references = m.reply.references,
        files = m.attachments.map(::fromGmail),
    )
}

/** What is wrong with the addresses, or null when the mail can go. */
fun addressProblem(d: Draft): String? {
    val all = splitAddresses(d.to, semicolons = true) + splitAddresses(d.cc, semicolons = true)
    if (all.isEmpty()) return "Add someone to send it to"
    return all.firstOrNull { !Regex("""[^\s@<>]+@[^\s@<>]+""").matches(address(it)) }?.let { "“$it” is not an address" }
}

private val markdown = listOf(TablesExtension.create(), StrikethroughExtension.create(), AutolinkExtension.create())
private val parser = Parser.builder().extensions(markdown).build()
private val renderer = HtmlRenderer.builder().extensions(markdown).softbreak("<br>\n").build()

/** Mail clients ignore stylesheets, so a code block carries its look with it. */
private const val PRE_STYLE =
    "margin:8px 0;padding:10px 12px;background:#f4f4f5;color:#1f2328;border-radius:6px;overflow-x:auto;font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:13px;line-height:1.45"

/** Markdown to the HTML that is sent, and shown in Preview. */
fun renderMarkdown(text: String): String =
    Jsoup.clean(renderer.render(parser.parse(text)), "", mailSafelist, org.jsoup.nodes.Document.OutputSettings().prettyPrint(false))
        .replace("<pre>", "<pre style=\"$PRE_STYLE\">")

fun Draft.toJson(): JSONObject =
    JSONObject().put("account", account).put("draftId", draftId).put("threadId", threadId).put("to", to).put("cc", cc)
        .put("subject", subject).put("text", text).put("inReplyTo", inReplyTo).put("references", references)
        .put("files", JSONArray(files.map { f ->
            JSONObject().put("name", f.name).put("type", f.type).put("size", f.size).put("copy", f.copy)
                .put("message", f.gmail?.messageId).put("attachment", f.gmail?.attachmentId)
        }))

private fun JSONObject.text(name: String): String? = if (has(name)) getString(name) else null

fun draftFromJson(j: JSONObject): Draft =
    Draft(
        j.text("account"), j.text("draftId"), j.text("threadId"), j.getString("to"), j.getString("cc"), j.getString("subject"),
        j.getString("text"), j.getString("inReplyTo"), j.getString("references"),
        j.getJSONArray("files").objects().map { f ->
            val gmail = f.text("message")?.let { Attachment(it, f.getString("attachment"), f.getString("name"), f.getString("type"), f.getLong("size")) }
            DraftFile(f.getString("name"), f.getString("type"), f.getLong("size"), f.getString("copy"), gmail)
        },
    )

/** The text ranges of fenced code blocks, fences included; an unclosed fence runs to the end, as in Markdown. */
fun codeBlockRanges(text: String): List<IntRange> {
    val out = mutableListOf<IntRange>()
    var start = -1
    var fence = ""
    var pos = 0
    for (line in text.split("\n")) {
        val end = pos + line.length
        val t = line.trimStart(' ')
        if (start < 0) {
            val m = Regex("^(`{3,}|~{3,})").find(t)
            if (m != null && line.length - t.length <= 3 && !(m.value[0] == '`' && '`' in t.drop(m.value.length))) {
                start = pos
                fence = m.value
            }
        } else if (line.length - t.length <= 3 && t.trimEnd().let { c -> c.length >= fence.length && c.all { it == fence[0] } }) {
            out += start until end
            start = -1
        }
        pos = end + 1
    }
    if (start >= 0) out += start until text.length
    return out
}
