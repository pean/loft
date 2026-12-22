package io.github.pean.loft

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Attachments and links, between loft and the rest of the phone. */
class AttachmentFiles(
    private val app: Application,
    private val scope: CoroutineScope,
    private val gmail: GmailClient,
    private val tokens: Tokens,
    private val say: (String) -> Unit,
) {
    /** Attaches files picked on the phone to the mail being written. */
    fun attach(uris: List<Uri>, composer: Composer) {
        val resolver = app.contentResolver
        // Only what another app shares: a file: address could point into loft's own storage.
        uris.filter { it.scheme == ContentResolver.SCHEME_CONTENT }.forEach { uri ->
            var name = "attachment"
            var type = ""
            try {
                type = resolver.getType(uri).orEmpty()
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
            } catch (_: Exception) {} // reading the file says what is wrong
            composer.attach(safeFilename(name), type.ifEmpty { "application/octet-stream" }) { resolver.openInputStream(uri) }
        }
    }

    fun openLink(url: String) {
        if (openable(url)) startOutside(Intent(Intent.ACTION_VIEW, cleanUrl(url.trim()).toUri()), "No app opens this link")
    }

    /** Downloads an attachment and hands it to the app that opens its kind. */
    fun open(account: String, a: Attachment) {
        scope.launch {
            try {
                val name = safeFilename(a.filename)
                val data = download(account, a)
                val file = withContext(Dispatchers.IO) {
                    val dir = File(app.cacheDir, "attachments/${safeFilename(a.messageId)}").apply { mkdirs() }
                    File(dir, name).apply { writeBytes(data) }
                }
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
                startOutside(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, typeOf(a)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "No app on this phone opens $name",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Could not open ${a.filename}: ${e.message}")
            }
        }
    }

    /** Saves attachments to the phone's Downloads. Android numbers a name that is taken. */
    fun save(account: String, attachments: List<Attachment>) {
        if (attachments.isEmpty()) return
        fun files(n: Int) = if (n == 1) "1 file" else "$n files"
        scope.launch {
            say("Saving ${files(attachments.size)}…")
            var saved = 0
            try {
                attachments.forEach { a ->
                    val data = download(account, a)
                    withContext(Dispatchers.IO) { saveToDownloads(safeFilename(a.filename), typeOf(a), data) }
                    saved++
                }
                say("Saved ${if (saved == 1) safeFilename(attachments[0].filename) else files(saved)} to Downloads")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Saved $saved of ${files(attachments.size)}. ${attachments[saved].filename}: ${e.message}")
            }
        }
    }

    private suspend fun download(account: String, a: Attachment): ByteArray = decodeData(gmail.attachment(tokens.get(account), a.messageId, a.attachmentId))

    private fun startOutside(intent: Intent, nothing: String) {
        try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            say(nothing)
        }
    }

    /** Senders often call everything octet-stream; the file name knows better. */
    private fun typeOf(a: Attachment): String {
        if (a.mimeType.isNotEmpty() && a.mimeType != "application/octet-stream") return a.mimeType
        val extension = safeFilename(a.filename).substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private fun saveToDownloads(name: String, type: String, data: ByteArray) {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, type)
            // Hidden from other apps until it is whole.
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no Downloads folder")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("can't write to Downloads")).use { it.write(data) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
