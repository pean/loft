package io.github.pean.loft

import org.jsoup.Jsoup
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

// Turning a mail's HTML into something safe to show, like the desktop's src/mail.ts.
// The WebView runs no scripts; the mail is sanitised first and carries its own
// Content-Security-Policy, so with images off nothing is fetched from the internet.

internal val mailSafelist: Safelist =
    Safelist.relaxed()
        .addTags("style", "center", "font", "hr", "s", "del", "ins", "address", "article", "aside", "section", "header", "footer", "main", "nav", "figure", "figcaption", "big", "tt", "wbr")
        .addAttributes(":all", "style", "class", "id", "align", "valign", "bgcolor", "background", "width", "height", "dir", "lang", "title", "border", "cellpadding", "cellspacing", "role")
        .addAttributes("font", "color", "face", "size")
        .addAttributes("td", "nowrap")
        .addAttributes("img", "hidden")
        .addAttributes("hr", "color", "size")
        .addProtocols("img", "src", "data")
        .removeProtocols("a", "href", "ftp")

/** The document for the WebView, and how many trackers were left out of it: pixels removed, links cleaned. */
class MailDocument(val html: String, val trackers: Int)

/**
 * Mail is always shown on light paper, so its styles for dark mode must not apply: a phone in dark mode
 * would match them and turn the mail's background black. Same rule as lightOnly in src/mail.ts.
 */
fun lightOnly(css: String): String =
    css.replace(Regex("""\(\s*prefers-color-scheme\s*:\s*dark\s*\)""", RegexOption.IGNORE_CASE), "(max-width: 0)")
        .replace(Regex("""\(\s*prefers-color-scheme\s*:\s*light\s*\)""", RegexOption.IGNORE_CASE), "(min-width: 0)")

/** The whole document for the WebView. */
fun mailDocument(html: String, imagesOn: Boolean): String = prepareMail(html, imagesOn).html

fun prepareMail(html: String, imagesOn: Boolean): MailDocument {
    val dirty = Jsoup.parse(html)
    // The cleaner only reads the body; styles usually sit in the head.
    dirty.head().select("style").reversed().forEach { dirty.body().prependChild(it) }
    dirty.select("style").forEach { style ->
        // the cleaner drops the media attribute, so its condition moves into the styles
        val media = style.attr("media").trim()
        val css = if (media.isEmpty()) style.data() else "@media $media {${style.data()}}"
        style.empty().appendChild(DataNode(lightOnly(css)))
    }
    val clean: Document = Cleaner(mailSafelist).clean(dirty)
    clean.outputSettings().prettyPrint(false)
    var trackers = 0
    // Pixels go even when images are allowed. With images off the rest go too.
    clean.select("img").filter { it.attr("src").trim().startsWith("http", ignoreCase = true) }.forEach {
        if (isTrackerImage(it)) {
            trackers++
            it.remove()
        } else if (!imagesOn) {
            it.remove()
        }
    }
    clean.select("a[href]").forEach {
        val href = it.attr("href")
        val cleaned = cleanUrl(href)
        if (cleaned != href) {
            trackers++
            it.attr("href", cleaned)
        }
    }
    fixContrast(clean, imagesOn)
    val remote = if (imagesOn) " https: http:" else ""
    val csp = "default-src 'none'; style-src 'unsafe-inline'; img-src data:$remote; font-src data:$remote; upgrade-insecure-requests"
    return MailDocument("""<!doctype html><html><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="$csp">
<meta name="viewport" content="width=device-width">
<style>
html { color-scheme: light !important; }
body { margin: 0; padding: 16px; font: 15px/1.5 sans-serif; color: #4c4f69; background: #eff1f5; overflow-wrap: anywhere; }
img { max-width: 100%; height: auto; }
a { color: #1e66f5; }
</style></head><body>${clean.body().html()}</body></html>""", trackers)
}

/** A link loft hands to the browser or mail app. Never intent: or other apps' schemes. */
fun openable(url: String): Boolean = Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE).containsMatchIn(url.trim())

/** Where the links are in plain text, without trailing punctuation. */
fun linkRanges(s: String): List<IntRange> =
    Regex("""\bhttps?://[^\s<>"')\]]+[^\s<>"')\].,;:!?]""", RegexOption.IGNORE_CASE).findAll(s).map { it.range }.toList()
