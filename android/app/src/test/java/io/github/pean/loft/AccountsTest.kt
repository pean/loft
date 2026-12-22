package io.github.pean.loft

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountsTest {
    private fun row(email: String, position: Int, group: String = "") = AccountRow(email, email, 0, position, group)

    private fun List<AccountRow>.order() = sortedBy { it.position }.map { it.email }

    private val three = listOf(row("a", 0), row("b", 1), row("c", 2))

    @Test
    fun `an account joining a group is listed with it and shares its colour`() {
        val out = withGroup(three.let { withGroup(it, "a", "Work") }, "c", "Work")
        assertEquals(listOf("a", "c", "b"), out.order())
        val colour = out.associate { it.email to it.hue }
        assertEquals(colour["a"], colour["c"])
        assertEquals(false, colour["a"] == colour["b"])
    }

    @Test
    fun `accounts with no group keep a colour each in order`() {
        assertEquals(listOf(0, 1, 2), arranged(sections(three)).map { it.hue })
    }

    @Test
    fun `an empty name takes the account out of its group`() {
        val grouped = withGroup(withGroup(three, "a", "Work"), "b", "Work")
        assertEquals("", withGroup(grouped, "a", "").first { it.email == "a" }.groupName)
    }

    @Test
    fun `moving an account swaps it with its neighbour in its group`() {
        val g = withGroup(withGroup(withGroup(three, "a", "W"), "b", "W"), "c", "W")
        assertEquals(listOf("b", "a", "c"), movedAccount(g, "a", 1).order())
        assertEquals(listOf("a", "b", "c"), movedAccount(g, "a", -1).order())
    }

    @Test
    fun `moving an account with no group moves it among the sections`() {
        val g = withGroup(withGroup(three, "a", "W"), "b", "W")
        assertEquals(listOf("c", "a", "b"), movedAccount(g, "c", -1).order())
    }

    @Test
    fun `moving a group moves its accounts together`() {
        val g = withGroup(withGroup(three, "b", "W"), "c", "W")
        assertEquals(listOf("b", "c", "a"), movedGroup(g, "W", -1).order())
    }

    @Test
    fun `renaming a group to an existing one joins them`() {
        val g = withGroup(withGroup(three, "a", "X"), "b", "Y")
        assertEquals(setOf("Y"), renamedGroup(g, "X", "Y").filter { it.email != "c" }.map { it.groupName }.toSet())
    }
}
