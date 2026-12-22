package io.github.pean.loft

import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same rules as the tests in src-tauri/src/mime.rs. */
class MimeTest {
    private fun mail(draft: Draft, name: String = "Peter", files: List<MailFile> = emptyList()) =
        String(buildMail(Outgoing("me@acme.example", name, "Thu, 17 Dec 2026 10:45:00 +0000", draft, "<p>hi</p>", files), "b"))

    private val draft = Draft("me@acme.example", to = "anna@x.se", subject = "Plan", text = "hi")

    @Test
    fun plainMail() {
        val m = mail(draft)
        assertTrue(m.startsWith("From: Peter <me@acme.example>\r\nDate: Thu, 17 Dec 2026 10:45:00 +0000\r\nTo: anna@x.se\r\nSubject: Plan\r\nMIME-Version: 1.0\r\n"))
        assertTrue("Content-Type: multipart/alternative; boundary=\"alt-b\"\r\n\r\n--alt-b\r\nContent-Type: text/plain; charset=utf-8" in m)
        assertTrue("<body>\r\n<p>hi</p>\r\n</body></html>\r\n--alt-b--\r\n" in m)
        assertFalse("Cc:" in m || "In-Reply-To" in m || "multipart/mixed" in m)
    }

    @Test
    fun repliesPointAtTheMailTheyAnswer() {
        val m = mail(draft.copy(inReplyTo = "<m1@x>", references = "<m0@x>"))
        assertTrue("In-Reply-To: <m1@x>\r\nReferences: <m0@x>\r\n <m1@x>\r\n" in m)
        // A saved draft already has the answered mail among its references.
        assertTrue("References: <m0@x>\r\n <m1@x>\r\n" in mail(draft.copy(inReplyTo = "<m1@x>", references = "<m0@x> <m1@x>")))
    }

    @Test
    fun headersCannotBeInjected() {
        val m = mail(draft.copy(to = "anna@x.se\r\nBcc: evil@x.se", subject = "Hi\nX-Evil: 1", cc = "\"A\r\nX: 1\" <a@x.se>"), name = "P\r\nX-Evil: 2")
        assertFalse(Regex("(?m)^(Bcc|X-Evil|X):").containsMatchIn(m.substringBefore("\r\n\r\n")))
        val file = mail(draft, files = listOf(MailFile("a\"\r\nX-Evil: 1", "text/plain\r\nX-Evil: 1", ByteArray(1))))
        assertFalse(Regex("(?m)^X-Evil:").containsMatchIn(file))
    }

    @Test
    fun namesAndSubjectsAreEncoded() {
        assertEquals("\"Ek, Bo\" <bo@x.se>", mailbox("Ek, Bo", "bo@x.se"))
        assertEquals("\"Ek, Bo\" <bo@x.se>,\r\n anna@x.se,\r\n \"A \\\"B\\\" C\" <a@x.se>", addressHeader("\"Ek, Bo\" <bo@x.se>; anna@x.se, \"A \\\"B\\\" C\" <a@x.se>"))
        assertEquals("=?UTF-8?B?w4VzYQ==?= <a@x.se>", mailbox("Åsa", "a@x.se"))
        val subject = "Räksmörgås på kontoret 🐦 ".repeat(8).trim()
        val lines = mail(draft.copy(subject = subject)).substringAfter("Subject: ").substringBefore("\r\nMIME").split("\r\n ")
        assertTrue(lines.size > 1 && lines.all { it.length <= 75 })
        assertEquals(subject, lines.joinToString("") { String(Base64.getDecoder().decode(it.removePrefix("=?UTF-8?B?").removeSuffix("?="))) })
    }

    @Test
    fun quotedPrintableKeepsTheText() {
        assertEquals("a =3D b=20\r\n=C3=A5\r\n", quotedPrintable("a = b \nå"))
        val long = quotedPrintable("å".repeat(100))
        assertTrue(long.lines().all { it.length <= 76 })
        assertEquals("=C3=A5".repeat(100), long.replace("=\r\n", "").trim())
    }

    @Test
    fun attachments() {
        val m = mail(draft, files = listOf(MailFile("plan.pdf", "application/pdf", ByteArray(100) { 1 }), MailFile("möte.txt", "text/plain", "x".toByteArray())))
        assertTrue("Content-Type: multipart/mixed; boundary=\"mix-b\"" in m)
        assertTrue("Content-Type: application/pdf\r\nContent-Disposition: attachment; filename=\"plan.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nAQEB" in m)
        assertTrue("filename*=UTF-8''m%C3%B6te.txt" in m)
        assertTrue(m.endsWith("eA==\r\n--mix-b--\r\n"))
        assertTrue(m.lines().all { it.length <= 78 })
    }

    @Test
    fun dates() {
        assertEquals("Fri, 4 Dec 2026 09:05:00 +0000", dateHeader(Instant.parse("2026-12-04T09:05:00Z")))
    }
}
