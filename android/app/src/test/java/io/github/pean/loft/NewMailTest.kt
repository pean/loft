package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Test

class NewMailTest {
    private fun row(id: String, dateMs: Long, unread: Boolean = true, inbox: Boolean = true, draft: Boolean = false) =
        ThreadRow("a@x.se", id, "1", "Ann", "Hi", "", dateMs, 1, unread, false, inbox, draft)

    private val checked = 10_000_000L

    @Test
    fun `a conversation is changed when it is new or has a newer history id`() {
        val seen = setOf("t1:5", "t2:7")
        val stubs = listOf(ThreadStub("t1", "5"), ThreadStub("t2", "9"), ThreadStub("t3", "1"))
        assertEquals(listOf("t2", "t3"), changedStubs(stubs, seen).map { it.id })
    }

    @Test
    fun `unread inbox mail from after the last check is fresh`() {
        assertEquals(listOf("t1"), freshMail(listOf(row("t1", checked + 1000)), checked).map { it.id })
    }

    @Test
    fun `read mail, drafts and mail outside the inbox are not fresh`() {
        val rows = listOf(row("t1", checked, unread = false), row("t2", checked, draft = true), row("t3", checked, inbox = false))
        assertEquals(emptyList<ThreadRow>(), freshMail(rows, checked))
    }

    @Test
    fun `old mail that came back to the inbox is not fresh`() {
        assertEquals(emptyList<ThreadRow>(), freshMail(listOf(row("t1", checked - 3_600_000)), checked))
    }
}
