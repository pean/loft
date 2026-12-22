package io.github.pean.loft

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

// Builds the RFC 5322 message Gmail drafts and sends: the Markdown you wrote as text/plain, its rendering as
// text/html, and attachments. The rules are the desktop app's, in src-tauri/src/mime.rs.

class MailFile(val name: String, val type: String, val bytes: ByteArray)

class Outgoing(
    val from: String,
    /** Your name as Gmail sends it; empty sends the bare address. */
    val fromName: String,
    val date: String,
    val draft: Draft,
    val html: String,
    val files: List<MailFile>,
)

private fun String.isAscii() = all { it.code < 128 }

/** Header-safe: no line breaks a typed value could use to add headers. */
private fun clean(s: String) = s.replace('\r', ' ').replace('\n', ' ')

/** A header value, as RFC 2047 encoded-words when it isn't plain ASCII. A word may be 75 long, so 45 bytes each. */
private fun word(s: String): String {
    if (s.isAscii() && "=?" !in s) return s
    val chunks = mutableListOf(StringBuilder())
    var size = 0
    s.codePoints().forEach { c ->
        val char = String(Character.toChars(c))
        val bytes = char.toByteArray().size
        if (size + bytes > 45) {
            chunks += StringBuilder()
            size = 0
        }
        size += bytes
        chunks.last().append(char)
    }
    return chunks.joinToString("\r\n ") { "=?UTF-8?B?${Base64.getEncoder().encodeToString(it.toString().toByteArray())}?=" }
}

/** `Name <address>`, with the name quoted or encoded as it needs. */
internal fun mailbox(name: String, email: String): String {
    val n = clean(name).trim()
    return when {
        n.isEmpty() -> clean(email)
        !n.isAscii() -> "${word(n)} <${clean(email)}>"
        n.all { it.isLetterOrDigit() || it in " !#$%&'*+-/=?^_`{|}~" } -> "$n <${clean(email)}>"
        else -> "\"${n.replace("\\", "\\\\").replace("\"", "\\\"")}\" <${clean(email)}>"
    }
}

private fun unquoted(name: String) = if (name.startsWith('"')) name.trim('"').replace(Regex("""\\(.)"""), "$1") else name

/** An address list as typed, one address a line, with names quoted or encoded and the addresses left alone. */
internal fun addressHeader(list: String): String =
    splitAddresses(clean(list), semicolons = true).joinToString(",\r\n ") { a ->
        val start = a.lastIndexOf('<')
        val end = a.lastIndexOf('>')
        if (start in 0 until end) mailbox(unquoted(a.substring(0, start).trim()), a.substring(start + 1, end).trim()) else a
    }

/** RFC 2045 quoted-printable, CRLF line ends, lines at most 76 long. */
internal fun quotedPrintable(text: String): String {
    val out = StringBuilder(text.length + text.length / 8)
    text.replace("\r\n", "\n").split('\n').forEach { line ->
        val bytes = line.toByteArray()
        var len = 0
        bytes.forEachIndexed { i, raw ->
            val b = raw.toInt() and 0xFF
            val space = b == 9 || b == 32
            val plain = (b == 9 || b in 32..126) && b != '='.code && !(space && i == bytes.lastIndex)
            val piece = if (plain) b.toChar().toString() else "=%02X".format(Locale.ROOT, b)
            // Leaves room for the soft break "=".
            if (len + piece.length > 75) {
                out.append("=\r\n")
                len = 0
            }
            len += piece.length
            out.append(piece)
        }
        out.append("\r\n")
    }
    return out.toString()
}

private val HeaderDate = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.US)

internal fun dateHeader(at: Instant): String = HeaderDate.format(at.atOffset(ZoneOffset.UTC))

private fun filenameParam(name: String): String {
    val n = clean(name).replace("\"", "")
    if (n.isAscii()) return "filename=\"$n\""
    val encoded = n.toByteArray().joinToString("") { raw ->
        val b = raw.toInt() and 0xFF
        val c = b.toChar()
        if (b < 128 && (c.isLetterOrDigit() || c in "._-")) c.toString() else "%%%02X".format(Locale.ROOT, b)
    }
    return "filename*=UTF-8''$encoded"
}

fun buildMail(m: Outgoing, boundary: String): ByteArray {
    val d = m.draft
    val head = StringBuilder()
    fun header(name: String, value: String) = head.append("$name: $value\r\n")
    header("From", mailbox(m.fromName, m.from))
    header("Date", clean(m.date))
    if (d.to.isNotBlank()) header("To", addressHeader(d.to))
    if (d.cc.isNotBlank()) header("Cc", addressHeader(d.cc))
    header("Subject", word(clean(d.subject)))
    if (d.inReplyTo.isNotEmpty()) {
        header("In-Reply-To", clean(d.inReplyTo))
        header("References", clean(d.references).split(' ').filter { it.isNotEmpty() && it != d.inReplyTo }.plus(clean(d.inReplyTo)).joinToString("\r\n "))
    }
    header("MIME-Version", "1.0")

    val alt = "alt-$boundary"
    fun text(type: String, body: String) =
        "--$alt\r\nContent-Type: $type; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n${quotedPrintable(body)}"
    // Spam filters score base64 text as "disguised", and a bare HTML fragment over a full document.
    val body = text("text/plain", d.text) +
        text("text/html", "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\"></head><body>\n${m.html}\n</body></html>") +
        "--$alt--\r\n"
    if (m.files.isEmpty()) return "${head}Content-Type: multipart/alternative; boundary=\"$alt\"\r\n\r\n$body".toByteArray()

    val mix = "mix-$boundary"
    val out = java.io.ByteArrayOutputStream()
    fun put(s: String) = out.write(s.toByteArray())
    put("${head}Content-Type: multipart/mixed; boundary=\"$mix\"\r\n\r\n")
    put("--$mix\r\nContent-Type: multipart/alternative; boundary=\"$alt\"\r\n\r\n$body")
    m.files.forEach { f ->
        put("--$mix\r\nContent-Type: ${clean(f.type)}\r\nContent-Disposition: attachment; ${filenameParam(f.name)}\r\nContent-Transfer-Encoding: base64\r\n\r\n")
        out.write(Base64.getMimeEncoder().encode(f.bytes))
        put("\r\n")
    }
    put("--$mix--\r\n")
    return out.toByteArray()
}
