package io.github.pean.loft

import java.net.URI
import org.jsoup.nodes.Element

// What loft keeps out of a mail: tracking parameters in links, and pixels that
// count opens. The same lists and cases as the desktop's src/mail.ts, and both
// are tested against fixtures/trackers.json.

/** Query parameters that only say who clicked from which mail. Lowercase; `utm_` is a prefix. */
private val trackingParams =
    setOf(
        "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "yclid", "twclid", "ttclid", "li_fat_id",
        "mc_eid", "mc_cid", "_hsenc", "_hsmi", "__hssc", "__hstc", "__hsfp", "hsctatracking", "igshid", "mkt_tok",
        "vero_id", "vero_conv", "oly_enc_id", "oly_anon_id", "_ga", "_gl", "s_cid", "ck_subscriber_id",
    )

/** Hosts, and where given a path start, that exist to count opens. */
private val trackerHosts =
    listOf(
        "list-manage.com" to "/track/open",
        "mandrillapp.com" to "/track/open",
        "sendgrid.net" to "/wf/open",
        "hubspotemail.net" to "/e2t/o",
        "facebook.com" to "/tr",
        "google-analytics.com" to "",
        "doubleclick.net" to "",
        "bat.bing.com" to "",
        "mailtrack.io" to "",
        "mailstat.us" to "",
        "getnotify.com" to "",
        "emltrk.com" to "",
        "readnotify.com" to "",
        "bananatag.com" to "",
        "yesware.com" to "",
    )

private fun isTrackingParam(name: String): Boolean = name.lowercase().let { it.startsWith("utm_") || it in trackingParams }

/** The link without tracking parameters. Everything else, byte for byte, stays. */
fun cleanUrl(url: String): String {
    if (!Regex("^https?:", RegexOption.IGNORE_CASE).containsMatchIn(url.trim())) return url
    val q = url.indexOf('?')
    if (q < 0) return url
    val hash = url.indexOf('#')
    if (hash in 0 until q) return url
    val end = if (hash < 0) url.length else hash
    val kept = url.substring(q + 1, end).split("&").filter { it.isNotEmpty() && !isTrackingParam(it.substringBefore("=")) }
    val query = if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
    return url.substring(0, q) + query + url.substring(end)
}

private fun dimension(v: String?): Double? =
    v?.let { Regex("""^\s*(\d+(?:\.\d+)?)\s*(?:px)?\s*$""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)?.toDouble() }

private fun styleValue(style: String, prop: String): String? =
    Regex("""(?:^|;)\s*$prop\s*:\s*([^;]+)""", RegexOption.IGNORE_CASE).find(style)?.groupValues?.get(1)?.trim()

/** A remote image that is there to be counted: tiny, hidden, or from a tracking host. */
fun isTrackerImage(img: Element): Boolean {
    val src = img.attr("src")
    if (!Regex("^\\s*https?:", RegexOption.IGNORE_CASE).containsMatchIn(src)) return false
    val style = img.attr("style")
    if (img.hasAttr("hidden")) return true
    if (styleValue(style, "display").equals("none", true) || styleValue(style, "visibility").equals("hidden", true)) return true
    val w = dimension(styleValue(style, "width")) ?: dimension(img.attr("width").ifEmpty { null })
    val h = dimension(styleValue(style, "height")) ?: dimension(img.attr("height").ifEmpty { null })
    if (w == 0.0 || h == 0.0 || (w != null && h != null && w <= 1 && h <= 1)) return true
    val uri = runCatching { URI(src.trim()) }.getOrNull() ?: return false
    val host = uri.host ?: return false
    val path = uri.path ?: ""
    return trackerHosts.any { (h2, p) ->
        (host == h2 || host.endsWith(".$h2")) && (p.isEmpty() || path == p || path.startsWith("$p/") || path.startsWith("$p."))
    }
}
