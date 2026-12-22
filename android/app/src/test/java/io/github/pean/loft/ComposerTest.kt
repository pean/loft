package io.github.pean.loft

import java.io.IOException
import java.util.Base64
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The composer against a small Gmail that keeps drafts. */
class ComposerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val drafts = mutableMapOf<String, JSONObject>()
    private val sent = mutableListOf<String>()
    private val log = mutableListOf<String>()
    private var offline = false
    private var loseSendAnswer = false

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val r = chain.request()
        val path = r.url.encodedPath.substringAfter("/me/")
        val body = r.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
        synchronized(log) {
            if (offline) throw IOException("offline")
            log += "${r.method} $path ${r.header("Authorization")!!.removePrefix("Bearer ")}"
            var code = 200
            fun raw() = String(Base64.getUrlDecoder().decode(JSONObject(body).getJSONObject("message").getString("raw")))
            val out = when {
                path == "settings/sendAs" -> """{"sendAs":[{"sendAsEmail":"me@a.example","displayName":"Peter"}]}"""
                path.startsWith("messages/") -> """{"data":"AQID"}"""
                path == "drafts/send" -> {
                    val d = drafts.remove(JSONObject(body).getString("id"))
                    if (d != null) sent += d.getString("raw") else code = 404
                    if (loseSendAnswer) throw IOException("timeout")
                    "{}"
                }
                r.method == "POST" -> "r${log.size}".let { id -> drafts[id] = JSONObject().put("raw", raw()); """{"id":"$id"}""" }
                r.method == "PUT" -> path.substringAfter('/').let { id -> if (id in drafts) drafts[id] = JSONObject().put("raw", raw()) else code = 404; """{"id":"$id"}""" }
                r.method == "DELETE" -> { drafts.remove(path.substringAfter('/')); "" }
                else -> "{}"
            }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(out.toResponseBody("application/json".toMediaType())).build()
        }
    }.build()

    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(main)
    private val said = mutableListOf<String>()
    private var kept: String? = null

    private fun composer() = Composer(scope, GmailClient(http), { it }, tmp.root, { kept }, { kept = it }, { said += it }, { _, _ -> })

    private fun run(what: suspend Composer.() -> Unit) = runBlocking { withContext(main) { composer().what() } }

    private suspend fun until(ok: () -> Boolean) = withTimeout(10_000) { while (!ok()) delay(5) }

    private val mail = Draft("me@a.example", to = "anna@x.se", subject = "Hi", text = "**hello**")

    @After
    fun stop() {
        scope.cancel()
        main.close()
    }

    @Test
    fun sendsOnce() = run {
        start(mail)
        send()
        send()
        close()
        until { writing.value == null }
        assertEquals(1, sent.size)
        assertTrue("From: Peter <me@a.example>" in sent[0] && "<strong>hello</strong>" in sent[0])
        assertEquals(listOf("Sent “Hi”"), said)
        assertTrue(drafts.isEmpty())
        assertNull(kept)
    }

    @Test
    fun savesWhileYouPauseAndWhenYouClose() = run {
        start(Draft("me@a.example"))
        edit { it.copy(subject = "One") }
        until { writing.value!!.status == "Saved to Drafts" }
        edit { it.copy(subject = "Two") }
        close()
        until { writing.value == null }
        assertTrue("Subject: Two" in drafts.values.single().getString("raw"))
        assertEquals(1, log.count { it.startsWith("POST drafts ") })
        assertEquals("Saved to Drafts", said.last())
    }

    @Test
    fun closingWithoutAChangeSavesNothing() = run {
        start(mail.copy(threadId = "t1"))
        close()
        assertNull(writing.value)
        assertTrue(log.isEmpty())
    }

    @Test
    fun aNewMailNeedsAnAccount() = run {
        start(Draft(null))
        edit { mail.copy(account = null) }
        send()
        assertFalse(writing.value!!.sending)
        close()
        assertTrue(writing.value!!.askAccount)
        choose("me@b.example")
        until { writing.value == null }
        assertTrue(log.last().endsWith("me@b.example"))
        assertEquals(1, drafts.size)
    }

    @Test
    fun changingAccountMovesTheDraft() = run {
        start(Draft("me@a.example"))
        edit { mail }
        leaving()
        until { writing.value!!.draft.draftId != null }
        choose("me@b.example")
        send()
        until { writing.value == null }
        assertTrue("From: me@b.example" in sent.single())
        assertTrue(drafts.isEmpty())
        assertEquals("me@a.example", log.single { it.startsWith("DELETE") }.substringAfterLast(' '))
    }

    @Test
    fun keepsTheDraftOnThePhoneWithoutAConnection() = run {
        offline = true
        start(Draft("me@a.example"))
        edit { mail }
        close()
        until { writing.value == null }
        assertNotNull(kept)
        // The app has been restarted since.
        offline = false
        val next = composer()
        next.flush()
        assertTrue("Subject: Hi" in drafts.values.single().getString("raw"))
        assertNull(kept)
        assertNull(next.writing.value)
    }

    @Test
    fun picksUpWhatYouWereWriting() = run {
        offline = true
        start(Draft(null))
        edit { it.copy(text = "half a") }
        leaving()
        assertEquals("half a", composer().writing.value!!.draft.text)
    }

    @Test
    fun warnsWhenAMailMayHaveBeenSent() = run {
        loseSendAnswer = true
        start(mail)
        send()
        until { !writing.value!!.sending }
        assertEquals(1, sent.size)
        assertTrue(said.last(), "may have been sent" in said.last())
        loseSendAnswer = false
        send()
        until { !writing.value!!.sending }
        assertTrue(said.last(), "Look in Sent" in said.last())
        assertEquals(1, sent.size)
        // Asked for once more, knowing that.
        send()
        until { writing.value == null }
        assertEquals(2, sent.size)
    }

    @Test
    fun attachments() = run {
        val big = ByteArray(200_000) { it.toByte() }
        start(mail.copy(files = listOf(fromGmail(Attachment("m1", "a1", "old.pdf", "application/pdf", 3)))))
        attach("new.bin", "application/octet-stream") { big.inputStream() }
        until { writing.value!!.draft.files.size == 2 }
        send()
        until { writing.value == null }
        val parts = sent.single().split("--mix-").filter { "Content-Disposition: attachment" in it }.map { Base64.getMimeDecoder().decode(it.substringAfter("\r\n\r\n")) }
        assertArrayEquals(byteArrayOf(1, 2, 3), parts[0])
        assertArrayEquals(big, parts[1])
        until { tmp.root.list()!!.isEmpty() }
    }

    @Test
    fun refusesMoreThanGmailTakes() = run {
        start(mail)
        attach("huge.bin", "application/octet-stream") { ByteArray(26 * 1024 * 1024).inputStream() }
        until { said.isNotEmpty() }
        assertTrue(said.single(), "25 MB" in said.single())
        assertTrue(writing.value!!.draft.files.isEmpty())
    }
}
