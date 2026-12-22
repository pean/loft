package io.github.pean.loft

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MessageTest {
    @get:Rule val tmp = TemporaryFolder()

    private val me = "me@acme.example"

    private fun fixture(name: String) = JSONObject(File("../../fixtures/threads/$name.json").readText())

    @Test
    fun readsAConversation() {
        val messages = parseMessages(me, fixture("planning"))
        // The draft is left out.
        assertEquals(listOf("p1", "p2", "p3"), messages.map { it.id })
        assertEquals("Anna Lind", messages[0].from)
        assertEquals("anna@acme.example", messages[0].fromEmail)
        assertEquals("me, Ek, Bo", messages[0].to)
        assertEquals("Anna Lind, me", messages[1].to)
        assertEquals("Looks good. I'd move the budget review to day two.", messages[1].snippet)
        // Latin-1 bytes are read in their charset.
        assertTrue(messages[1].text!!.endsWith("Bo på räksmörgåskontoret"))
        assertEquals(
            listOf(
                Attachment("p3", "att-agenda", "q1-agenda.pdf", "application/pdf", 184320),
                Attachment("p3", "att-hiring", "hiring-plan.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", 41984),
            ),
            messages[2].attachments,
        )
        assertNull(messages[0].authWarning)
    }

    @Test
    fun fillsInlineImages() {
        val thread = fixture("newsletter")
        val related = thread.getJSONArray("messages").getJSONObject(0).getJSONObject("payload").getJSONArray("parts")
        related.getJSONObject(1).getJSONObject("body").remove("data")
        assertTrue(parseMessages(me, thread).single().html!!.contains("cid:logo@rail.example"))
        val missing = missingImages(thread).single()
        assertEquals("n1" to "att-logo", missing.messageId to missing.attachmentId)
        missing.fill("AQID")
        assertTrue(missingImages(thread).isEmpty())
        assertTrue(parseMessages(me, thread).single().html!!.contains("data:image/png;base64,AQID"))
    }

    @Test
    fun defusesHtml() {
        val html = parseMessages(me, fixture("newsletter")).single().html!!
        val on = mailDocument(html, imagesOn = true)
        for (bad in listOf("<script", "pwned", "onclick", "onload", "javascript:", "<form", "<input")) {
            assertFalse(bad, on.contains(bad, ignoreCase = true))
        }
        assertTrue(on.contains(".lead{color:#205030}"))
        assertTrue(on.contains("bgcolor=\"#eeeeee\""))
        assertTrue(on.contains("https://rail.example/book"))
        // The pixel goes even when images are on.
        assertFalse(on.contains("track.example"))
        assertTrue(on.contains("data:image/png;base64,"))
        assertTrue(on.contains("img-src data: https: http:;"))
        val off = mailDocument(html, imagesOn = false)
        assertFalse(off.contains("track.example"))
        assertTrue(off.contains("data:image/png;base64,"))
        assertTrue(off.contains("img-src data:; font-src data:;"))
    }

    @Test
    fun darkModeStylesNeverApply() {
        val out = mailDocument(
            """<html><head><style>@media (prefers-color-scheme: dark){body{background:#000}}</style>
            <style media="(prefers-color-scheme: dark)">p{color:#fff}</style></head><body><p>Hi</body></html>""",
            true,
        )
        assertTrue(out.contains("@media (max-width: 0){body{background:#000}}"))
        assertTrue(out.contains("@media (max-width: 0) {p{color:#fff}}"))
        assertFalse(out.contains("prefers-color-scheme"))
    }

    @Test
    fun stylesCannotCloseTheirTag() {
        val out = mailDocument("<style>a{}</style><svg><style><img src=x onerror=alert(1)></style></svg><p>ok", true)
        assertFalse(out.contains("onerror"))
        assertTrue(out.contains("ok"))
    }

    @Test
    fun warnsOnlyOnGmailsOwnFailedChecks() {
        assertTrue(parseMessages(me, fixture("newsletter")).single().authWarning!!.contains("DMARC"))
        assertTrue(authWarning("mx.google.com; spf=softfail smtp.mailfrom=x.se")!!.contains("SPF and DKIM"))
        assertNull(authWarning("mx.google.com; dkim=pass; spf=fail"))
        assertNull(authWarning("evil.example; dmarc=fail"))
        assertNull(authWarning(null))
    }

    @Test
    fun linksAndFiles() {
        val s = "See https://a.example/x?y=1. Thanks"
        assertEquals(listOf("https://a.example/x?y=1"), linkRanges(s).map { s.substring(it) })
        assertTrue(openable("HTTPS://a.example") && openable("mailto:a@x.se"))
        assertFalse(openable("intent://x") || openable("javascript:alert(1)") || openable("file:///etc"))
        assertEquals("config", safeFilename("../../.ssh/config"))
        assertEquals("hidden", safeFilename(".hidden"))
        assertEquals("a_b.pdf", safeFilename("a:b.pdf"))
        assertEquals("attachment", safeFilename(".."))
        assertEquals("180 KB", fileSize(184320))
        assertEquals("1.5 MB", fileSize(1572864))
    }

    @Test
    fun messageDates() {
        val zone = ZoneId.of("Europe/Stockholm")
        val now = Instant.parse("2026-12-18T12:00:00Z")
        fun at(s: String) = messageDate(Instant.parse(s).toEpochMilli(), now, zone, Locale.ENGLISH)
        assertEquals("Today, 11:46", at("2026-12-18T10:46:00Z"))
        assertEquals("16 Dec, 10:12", at("2026-12-16T09:12:00Z"))
        assertEquals("16 Dec 2025, 10:12", at("2025-12-16T09:12:00Z"))
    }

    @Test
    fun keepsConversationsOnDisk() {
        val bodies = Bodies(tmp.root)
        assertNull(bodies.read(me, "planning"))
        bodies.write(me, fixture("planning"))
        bodies.write(me, fixture("newsletter"))
        assertEquals(3, parseMessages(me, bodies.read(me, "planning")!!).size)
        bodies.keepOnly(me, setOf("planning"))
        assertTrue(bodies.has(me, "planning"))
        assertFalse(bodies.has(me, "newsletter"))
        bodies.deleteAccount(me)
        assertFalse(bodies.has(me, "planning"))
    }

    @Test
    fun knowsAStaleConversation() {
        val row = ThreadRow(me, "planning", "100", "", "", "", 0, 3, unread = false, starred = false)
        assertTrue(isFresh(fixture("planning"), row))
        assertFalse(isFresh(fixture("planning"), row.copy(historyId = "101")))
    }
}
