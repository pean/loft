package io.github.pean.loft

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

private const val RECENT_LABELS = 5

/** Each account's own labels, for the drawer and the label sheet, and the ones moved to lately. */
class Labels(
    private val scope: CoroutineScope,
    private val dao: LoftDao,
    private val gmail: GmailClient,
    private val tokens: Tokens,
    private val prefs: Prefs,
) {
    val all = MutableStateFlow<Map<String, List<Label>>>(emptyMap())

    /** Asks Gmail for the labels again. An account that can't be reached keeps those it had. */
    fun refresh() {
        scope.launch {
            dao.accountList().forEach { a ->
                launch {
                    try {
                        // Read first, then add: the accounts answer in any order.
                        val own = gmail.labels(tokens.get(a.email))
                        all.value += a.email to own
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {}
                }
            }
        }
    }

    /** The account's labels, from Gmail the first time. */
    suspend fun of(account: String): List<Label> = all.value[account] ?: gmail.labels(tokens.get(account)).also { all.value += account to it }

    /** Makes a label in Gmail. The account's labels are read again the next time they are asked for. */
    suspend fun create(account: String, name: String): Label {
        val label = gmail.createLabel(tokens.get(account), name)
        all.value -= account
        return label
    }

    fun forget(account: String) {
        all.value -= account
    }

    fun recents(account: String): List<Label> =
        prefs.string("recent_$account").orEmpty().lines().filter { it.contains('\t') }.map { Label(it.substringBefore('\t'), it.substringAfter('\t')) }

    fun remember(account: String, label: Label) {
        val list = (listOf(label) + recents(account).filter { it.id != label.id }).take(RECENT_LABELS)
        prefs.putString("recent_$account", list.joinToString("\n") { it.id + "\t" + it.name })
    }
}
