package io.github.pean.loft

import android.content.Intent
import android.net.Uri
import java.net.URLDecoder

// Other apps starting a mail in loft: mailto: links, Share, and the Compose shortcut on the app icon.

/** What another app wants written, and the files to attach. */
data class Incoming(val draft: Draft, val files: List<Uri> = emptyList())

/** A `mailto:` link as a draft: `mailto:a@b.c?cc=…&subject=…&body=…`, RFC 6068. A `+` is a plus, not a space. */
fun mailtoDraft(link: String, account: String? = null): Draft? {
    if (!link.startsWith("mailto:", ignoreCase = true)) return null
    val rest = link.substring("mailto:".length).substringBefore('#')
    fun decode(s: String) = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }
    val query = rest.substringAfter('?', "")
    val fields = query.split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=').lowercase() to decode(it.substringAfter('=', "")) }
    fun all(name: String) = fields.filter { it.first == name }.map { it.second }
    // Addresses may come in the path, in `to=`, or both.
    val to = (listOf(decode(rest.substringBefore('?'))) + all("to")).filter { it.isNotBlank() }
    return Draft(
        account,
        to = to.joinToString(", "),
        cc = all("cc").filter { it.isNotBlank() }.joinToString(", "),
        subject = all("subject").firstOrNull().orEmpty(),
        text = all("body").firstOrNull().orEmpty().replace("\r\n", "\n"),
    )
}

/** The mail an intent asks for, or null when it asks for something else. */
fun incomingMail(intent: Intent, account: String? = null): Incoming? {
    val extraTo = intent.getStringArrayExtra(Intent.EXTRA_EMAIL).orEmpty().filter { it.isNotBlank() }
    val extraCc = intent.getStringArrayExtra(Intent.EXTRA_CC).orEmpty().filter { it.isNotBlank() }
    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    return when (intent.action) {
        Intent.ACTION_SENDTO, Intent.ACTION_VIEW -> {
            val base = intent.dataString?.let { mailtoDraft(it, account) } ?: return null
            Incoming(
                base.copy(
                    to = (listOf(base.to) + extraTo).filter { it.isNotBlank() }.joinToString(", "),
                    cc = (listOf(base.cc) + extraCc).filter { it.isNotBlank() }.joinToString(", "),
                    subject = base.subject.ifEmpty { subject.orEmpty() },
                    text = base.text.ifEmpty { text.orEmpty() },
                ),
                streams(intent),
            )
        }
        Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE ->
            Incoming(
                Draft(account, to = extraTo.joinToString(", "), cc = extraCc.joinToString(", "), subject = subject.orEmpty(), text = text.orEmpty()),
                streams(intent),
            )
        else -> null
    }
}

@Suppress("DEPRECATION")
private fun streams(intent: Intent): List<Uri> =
    if (intent.action == Intent.ACTION_SEND_MULTIPLE) intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    else listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
