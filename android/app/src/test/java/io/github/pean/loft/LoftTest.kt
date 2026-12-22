package io.github.pean.loft

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoftTest {
    @Test
    fun senderNames() {
        assertEquals("Anna Lind", senderName("\"Anna Lind\" <anna@acme.example>", "me@x.se"))
        assertEquals("nord@rail.example", senderName("nord@rail.example", "me@x.se"))
        assertEquals("me", senderName("Peter <ME@x.se>", "me@x.se"))
    }

    @Test
    fun suggestedNames() {
        assertEquals("work", suggestedName("me@work.example"))
        assertEquals("me", suggestedName("me@gmail.com"))
    }

    @Test
    fun listDates() {
        val zone = ZoneId.of("Europe/Stockholm")
        val now = Instant.parse("2026-12-18T10:00:00Z")
        fun at(s: String) = listDate(Instant.parse(s).toEpochMilli(), now, zone, Locale.ENGLISH)
        assertEquals("09:04", at("2026-12-18T08:04:00Z"))
        assertEquals("Yesterday", at("2026-12-17T08:04:00Z"))
        assertEquals("Tue", at("2026-12-15T08:04:00Z"))
        assertEquals("1 Dec", at("2026-12-01T08:04:00Z"))
        assertEquals("1 Dec 2025", at("2025-12-01T08:04:00Z"))
    }

    @Test
    fun parsesThreadList() {
        val stubs = parseThreadList("""{"threads":[{"id":"a","historyId":"9"},{"id":"b","historyId":"4"}]}""")
        assertEquals(listOf(ThreadStub("a", "9"), ThreadStub("b", "4")), stubs)
        assertTrue(parseThreadList("""{"resultSizeEstimate":0}""").isEmpty())
    }

    @Test
    fun parsesThread() {
        val json = """{"id":"t1","historyId":"77","messages":[
          {"labelIds":["INBOX"],"snippet":"first","internalDate":"1000",
           "payload":{"headers":[{"name":"Subject","value":"Plans"},{"name":"From","value":"Bo <bo@x.se>"}]}},
          {"labelIds":["INBOX","UNREAD","STARRED"],"snippet":"It&#39;s on &amp; booked","internalDate":"2000",
           "payload":{"headers":[{"name":"From","value":"\"Anna Lind\" <anna@x.se>"}]}}]}"""
        val row = parseThread("me@x.se", json)
        assertEquals("Anna Lind", row.sender)
        assertEquals("Plans", row.subject)
        assertEquals("It's on & booked", row.snippet)
        assertEquals(2000L, row.dateMs)
        assertEquals(2, row.count)
        assertTrue(row.unread)
        assertTrue(row.starred)
        assertTrue(row.inbox)
        assertEquals("77", row.historyId)
    }

    @Test
    fun readThreadWithoutSubject() {
        val json = """{"id":"t","historyId":"1","messages":[{"labelIds":["INBOX"],"payload":{"headers":[]}}]}"""
        val row = parseThread("me@x.se", json)
        assertEquals("(no subject)", row.subject)
        assertFalse(row.unread)
    }

    @Test
    fun aDraftIsTaggedButDoesNotMoveTheConversation() {
        fun message(labels: String, at: Int) =
            """{"labelIds":[$labels],"snippet":"$at","internalDate":"$at","payload":{"headers":[{"name":"From","value":"Bo <bo@x.se>"}]}}"""
        val row = parseThread("me@x.se", """{"id":"t","messages":[${message("\"INBOX\"", 1000)},${message("\"DRAFT\"", 4000)}]}""")
        assertTrue(row.draft)
        assertEquals(1000L, row.dateMs)
        assertEquals(1, row.count)
        assertTrue(row.inbox)
        val alone = parseThread("me@x.se", """{"id":"t","messages":[${message("\"DRAFT\"", 4000)}]}""")
        assertTrue(alone.draft)
        assertEquals(4000L, alone.dateMs)
        assertEquals(1, alone.count)
    }

    @Test
    fun gmailAddress() {
        assertEquals("https://mail.google.com/mail/?authuser=me%40x.se#all/18c1", gmailUrl("me@x.se", "18c1"))
    }
}
