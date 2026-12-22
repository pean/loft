package io.github.pean.loft

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same rules as src/compose.test.ts. */
class DraftTest {
    private val me = listOf("me@acme.example")
    private val headers = ReplyHeaders(
        from = "Anna <anna@x.se>", to = "me@acme.example, bo@x.se", cc = "Cleo <cleo@x.se>, anna@x.se",
        messageId = "<m1@x>", references = "<m0@x>", subject = "Plan",
    )
    private val mail = Message("m1", "Anna", "anna@x.se", "", 0, "", "Hi\n\nSee you", null, emptyList(), null, reply = headers)

    private fun reply(h: ReplyHeaders, m: Message = mail) = replyDraft(me[0], "t1", "Plan", m.copy(reply = h), me)

    @Test
    fun splitsWhatYouType() {
        assertEquals(listOf("\"Ek, Bo\" <bo@x.se>", "anna@x.se", "<c,d@x.se>"), splitAddresses("\"Ek, Bo\" <bo@x.se>, anna@x.se; <c,d@x.se>", semicolons = true))
    }

    @Test
    fun repliesToEveryoneButMe() {
        val d = reply(headers)
        assertEquals("Anna <anna@x.se>", d.to)
        assertEquals("bo@x.se, Cleo <cleo@x.se>", d.cc)
        assertEquals("Re: Plan", d.subject)
        assertEquals("<m1@x>", d.inReplyTo)
        assertEquals("t1", d.threadId)
        assertTrue(d.text.startsWith("\n\nOn ") && "Anna wrote:\n> Hi\n>\n> See you\n" in d.text)
    }

    @Test
    fun repliesToReplyTo() {
        val d = reply(headers.copy(replyTo = "list@x.se", subject = "RE: Plan"))
        assertEquals("list@x.se", d.to)
        assertEquals("RE: Plan", d.subject)
    }

    @Test
    fun replyingToMyOwnMailGoesToItsRecipients() {
        val d = reply(headers.copy(from = "Me Myself <me@acme.example>", to = "bo@x.se", cc = ""), mail.copy(from = "me"))
        assertEquals("bo@x.se", d.to)
        assertEquals("", d.cc)
        assertTrue("Me Myself wrote:" in d.text)
    }

    @Test
    fun forwardsWithAttachments() {
        val a = Attachment("m1", "a1", "plan.pdf", "application/pdf", 10)
        val d = forwardDraft(me[0], "Plan", mail.copy(attachments = listOf(a)))
        assertEquals("Fwd: Plan", d.subject)
        assertEquals("", d.to)
        assertNull(d.threadId)
        assertTrue("From: Anna <anna@x.se>" in d.text && "Cc: Cleo" in d.text && d.text.endsWith("\n\nHi\n\nSee you\n"))
        assertEquals(listOf(a), d.files.map { it.gmail })
        assertEquals(d, draftFromJson(JSONObject(d.toJson().toString())))
    }

    @Test
    fun quotesHtmlMail() {
        assertEquals("Hi Bo\nTwo\n\nEnd & out", plainText(mail.copy(text = null, html = "<style>p{}</style><p>Hi\n <b>Bo</b></p>Two<br><br><div>End &amp; out</div>")))
    }

    @Test
    fun rendersMarkdown() {
        val html = renderMarkdown("**hi** <script>alert(1)</script>\nline two\n\n| a |\n|---|\n| b |\n\n~~no~~ https://x.se")
        assertTrue("<strong>hi</strong>" in html && "<br>" in html && "<td>b</td>" in html && "<del>no</del>" in html && "href=\"https://x.se\"" in html)
        assertFalse("script" in html)
    }

    @Test
    fun rendersCodeBlockAsOneStyledBlock() {
        val html = renderMarkdown("```ruby\ndef a\n  1\nend\n```")
        assertEquals(1, Regex("<pre ").findAll(html).count())
        assertTrue("background:#f4f4f5" in html && "def a\n  1\nend" in html)
    }

    @Test
    fun findsFencedCodeBlocks() {
        val text = "hi\n```ruby\nx = 1\n```\nafter\n~~~\nopen"
        val r = codeBlockRanges(text)
        assertEquals(2, r.size)
        assertEquals("```ruby\nx = 1\n```", text.substring(r[0].first, r[0].last + 1))
        assertEquals("~~~\nopen", text.substring(r[1].first, r[1].last + 1))
        assertTrue(codeBlockRanges("use ```x``` inline").isEmpty())
    }

    @Test
    fun emptyAndAddresses() {
        assertTrue(Draft("a").isEmpty)
        assertFalse(Draft("a", draftId = "r1").isEmpty)
        assertNotNull(addressProblem(Draft("a")))
        assertNotNull(addressProblem(Draft("a", to = "Ek, Bo <bo@x.se>")))
        assertNull(addressProblem(Draft("a", cc = "\"Ek, Bo\" <bo@x.se>; anna@x.se")))
    }

    @Test
    fun quoteDates() {
        val zone = ZoneId.of("Europe/Stockholm")
        assertEquals("Thu, 17 Dec 2026 at 11:45", quoteDate(LocalDateTime.of(2026, 12, 17, 11, 45).atZone(zone).toInstant().toEpochMilli(), zone))
    }

    @Test
    fun opensAGmailDraft() {
        val thread = JSONObject(File("../../fixtures/threads/planning.json").readText())
        val message = thread.getJSONArray("messages").objects().last()
        assertEquals("[\"DRAFT\"]", JSONArray(message.getJSONArray("labelIds").toString()).toString())
        val d = parseDraft(me[0], JSONObject().put("id", "r1").put("message", message.put("threadId", "t1")))
        assertEquals("r1", d.draftId)
        assertEquals("t1", d.threadId)
        assertFalse(d.text.isBlank() || d.isEmpty)
    }
}
