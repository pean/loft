package io.github.pean.loft

import java.io.File
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// The same cases as src/mail.test.ts: fixtures/trackers.json is shared.
class TrackersTest {
    private val shared = JSONObject(File("../../fixtures/trackers.json").readText())

    @Test
    fun cleansLinks() {
        val links = shared.getJSONArray("links")
        for (i in 0 until links.length()) {
            val c = links.getJSONObject(i)
            assertEquals(c.getString("in"), c.getString("out"), cleanUrl(c.getString("in")))
        }
    }

    @Test
    fun recognisesPixels() {
        val pixels = shared.getJSONArray("pixels")
        for (i in 0 until pixels.length()) {
            val c = pixels.getJSONObject(i)
            val img = Jsoup.parseBodyFragment(c.getString("img")).selectFirst("img")!!
            assertEquals(c.getString("img"), c.getBoolean("tracker"), isTrackerImage(img))
        }
    }

    private val mail =
        """<p>Hi</p><img src="https://shop.example/hero.jpg" width="600">
        <img src="https://shop.example/p.gif" width="1" height="1">
        <img src="https://shop.example/h.gif" hidden>
        <a href="https://shop.example/a?utm_source=n&id=1">Sale</a>"""

    @Test
    fun dropsPixelsEvenWithImagesOnAndCountsThem() {
        val on = prepareMail(mail, imagesOn = true)
        assertTrue(on.html.contains("hero.jpg"))
        assertFalse(on.html.contains("p.gif"))
        assertFalse(on.html.contains("h.gif"))
        assertTrue(on.html.contains("href=\"https://shop.example/a?id=1\""))
        assertEquals(3, on.trackers)
    }

    @Test
    fun withImagesOffLoadsNothingAndStillCounts() {
        val off = prepareMail(mail, imagesOn = false)
        assertFalse(off.html.contains("hero.jpg"))
        assertEquals(3, off.trackers)
    }

    @Test
    fun countsNothingForACleanMail() {
        assertEquals(0, prepareMail("<p>Hi</p>", true).trackers)
    }
}
