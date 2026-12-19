package io.github.pean.loft

import java.io.File
import java.net.URLEncoder
import org.json.JSONObject

/**
 * Full conversations on the phone, one file each, as Gmail sent them. Files and not Room: a long mail
 * is more than a database row can be read back with.
 */
class Bodies(private val root: File) {
    private fun dir(account: String) = File(root, URLEncoder.encode(account, "UTF-8"))

    private fun file(account: String, thread: String): File {
        require(thread.isNotEmpty() && thread.all { it.isLetterOrDigit() }) { "not a Gmail thread id" }
        return File(dir(account), "$thread.json")
    }

    fun read(account: String, thread: String): JSONObject? =
        try {
            JSONObject(file(account, thread).readText())
        } catch (_: Exception) {
            null
        }

    fun write(account: String, thread: JSONObject) {
        val file = file(account, thread.getString("id"))
        file.parentFile!!.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(thread.toString())
        if (!tmp.renameTo(file)) tmp.delete()
    }

    fun has(account: String, thread: String): Boolean = file(account, thread).exists()

    /** Deletes every conversation that isn't in [threads]. */
    fun keepOnly(account: String, threads: Set<String>) {
        dir(account).listFiles()?.filter { it.name.substringBefore('.') !in threads }?.forEach { it.delete() }
    }

    fun deleteAccount(account: String) {
        dir(account).deleteRecursively()
    }
}

/** Whether a cached conversation is at least as new as the inbox row. */
fun isFresh(cached: JSONObject, row: ThreadRow): Boolean =
    (cached.optString("historyId").toLongOrNull() ?: 0) >= (row.historyId.toLongOrNull() ?: 0)
