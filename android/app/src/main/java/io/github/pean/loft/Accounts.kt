package io.github.pean.loft

/** Accounts that share a group, as the drawer lists them. An account with no group stands alone. */
data class Section(val group: String, val accounts: List<AccountRow>)

/** Groups in the order they first appear, each with its accounts in order, like desktop's sidebar. */
fun sections(accounts: List<AccountRow>): List<Section> {
    val out = mutableListOf<Section>()
    for (a in accounts.sortedBy { it.position }) {
        val at = if (a.groupName.isEmpty()) -1 else out.indexOfFirst { it.group == a.groupName }
        if (at < 0) out += Section(a.groupName, listOf(a)) else out[at] = out[at].copy(accounts = out[at].accounts + a)
    }
    return out
}

/**
 * The accounts in the order the sections are in, numbered again. Each group has one colour for all its accounts,
 * and an account with no group has its own, handed out in that order.
 */
fun arranged(sections: List<Section>): List<AccountRow> =
    sections.flatMapIndexed { colour, s -> s.accounts.map { it.copy(groupName = s.group, hue = colour) } }
        .mapIndexed { i, a -> a.copy(position = i) }

fun withGroup(accounts: List<AccountRow>, email: String, group: String): List<AccountRow> =
    arranged(sections(accounts.map { if (it.email == email) it.copy(groupName = group.trim()) else it }))

fun renamedGroup(accounts: List<AccountRow>, group: String, to: String): List<AccountRow> =
    arranged(sections(accounts.map { if (it.groupName == group) it.copy(groupName = to.trim()) else it }))

/** Moves an account one place up (-1) or down (1) among those of its group, or among the sections when it has none. */
fun movedAccount(accounts: List<AccountRow>, email: String, by: Int): List<AccountRow> {
    val all = sections(accounts)
    val at = all.indexOfFirst { s -> s.accounts.any { it.email == email } }
    if (at < 0) return accounts
    val s = all[at]
    if (s.group.isEmpty()) return arranged(swapped(all, at, by))
    val i = s.accounts.indexOfFirst { it.email == email }
    return arranged(all.toMutableList().also { it[at] = s.copy(accounts = swapped(s.accounts, i, by)) })
}

fun movedGroup(accounts: List<AccountRow>, group: String, by: Int): List<AccountRow> {
    val all = sections(accounts)
    return arranged(swapped(all, all.indexOfFirst { it.group == group }, by))
}

private fun <T> swapped(list: List<T>, at: Int, by: Int): List<T> {
    val to = at + by
    if (at !in list.indices || to !in list.indices) return list
    return list.toMutableList().also { val x = it[at]; it[at] = it[to]; it[to] = x }
}
