package io.github.pean.loft

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** fixContrast's cases in src/mail.test.ts, and the styles Android has to work out by itself. */
class ContrastTest {
    private val ink = "color:#4c4f69 !important"
    private val white = "color:#ffffff !important"

    /** The style of the element called x, once loft has been over the mail. */
    private fun style(html: String, imagesOn: Boolean = false): String =
        Jsoup.parse(mailDocument(html, imagesOn)).getElementById("x")!!.attr("style")

    @Test
    fun computesContrast() {
        assertEquals(21.0, contrast(parseColour("black")!!, parseColour("#fff")!!), 0.01)
    }

    @Test
    fun readsColours() {
        val red = Rgba(255.0, 0.0, 0.0)
        for (c in listOf("red", "#F00", "#ff0000", "rgb(255, 0, 0)", "rgb(100% 0% 0%)", "hsl(0, 100%, 50%)", "rgba(255,0,0,1)")) assertEquals(c, red, parseColour(c))
        assertEquals(0.5, parseColour("rgb(0 0 0 / 50%)")!!.a, 0.0)
        for (c in listOf("", "#ggg", "#12345", "var(--x)", "rgb(1,2)", "10px")) assertEquals(c, null, parseColour(c))
    }

    @Test
    fun darkensWhiteTextLeftOnThePaper() {
        assertEquals(ink, style("""<p id="x" style="color:#ffffff">Hello"""))
        assertEquals(ink, style("""<font id="x" color="white">Hello</font>"""))
        assertEquals(ink, style("""<style>.hero a{color:#fff !important}</style><div class="hero"><a id="x" href="https://a.example">Go</a></div>"""))
        assertEquals("$ink;font-size:20px", style("""<p id="x" style="color:white !important; font-size:20px">Hello"""))
    }

    @Test
    fun leavesReadableTextAlone() {
        assertEquals("color:#000000", style("""<p id="x" style="color:#000000">Hello"""))
        assertEquals("color:#fff", style("""<table bgcolor="#112233"><tr><td id="x" style="color:#fff">Hello</table>"""))
        assertEquals("color:#fff", style("""<style>div.b{background:#123 url(https://a.example/i.png) no-repeat}</style><div class="b"><p id="x" style="color:#fff">Hello</div>"""))
        assertEquals("", style("""<a id="x" href="https://a.example">Go</a>"""))
    }

    @Test
    fun whitensDarkTextOnADarkBackground() {
        assertEquals(white, style("""<div style="background-color:#111"><p id="x">Hello</div>"""))
    }

    @Test
    fun aBackgroundImageCountsWhenItShows() {
        val banner = """<div style="background:url(https://a.example/dark.jpg)"><p id="x" style="color:#fff">Hello</div>"""
        assertEquals(ink, style(banner, imagesOn = false))
        assertEquals("color:#fff", style(banner, imagesOn = true))
    }

    @Test
    fun followsTheCascade() {
        // Inherited, then beaten by a more specific rule, a later one and !important.
        assertEquals(ink, style("""<style>.w{color:#fff}</style><div class="w"><p id="x">Hello</div>"""))
        assertEquals("", style("""<style>#x{color:#000} p{color:#fff} .w{color:#fff}</style><p id="x" class="w">Hello"""))
        assertEquals(ink, style("""<style>p{color:#000} p{color:#fff}</style><p id="x">Hello"""))
        assertEquals("color:#fff", style("""<style>p{color:#000 !important}</style><p id="x" style="color:#fff">Hello"""))
        assertEquals("", style("""<style>a:hover{color:#fff} p::before{color:#fff} /* p{color:#fff} */</style><p id="x">Hello"""))
    }

    @Test
    fun mediaQueriesForAPhoneOnLightPaper() {
        for (q in listOf("screen", "only screen and (max-width: 600px)", "print, screen", "(prefers-color-scheme: light)", "not print")) assertTrue(q, mediaApplies(q))
        for (q in listOf("print", "(min-width:601px)", "(prefers-color-scheme: dark)", "not screen")) assertFalse(q, mediaApplies(q))
        assertEquals(ink, style("""<style>@media print{p{color:#000}} @media (max-width:600px){p{color:#fff}}</style><p id="x">Hello"""))
    }

    @Test
    fun brokenStylesAreNoTrouble() {
        for (css in listOf("p{color:#fff", "}{", "@media{", "p{{color:red}}", "@import 'x'; p > {color:#fff}", ":::{color:red}", "p:not({color:red}")) {
            assertTrue(css, "Hello" in mailDocument("<style>$css</style><p>Hello", false))
        }
    }
}
