package io.github.pean.loft

import kotlin.math.pow
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Selector

// Text the sender made light for a dark background that never arrived (blocked image, stripped style) is unreadable
// on loft's paper. The rule is the desktop app's fixContrast in src/mail.ts, but the WebView runs no scripts that
// could measure the page, so the colours are worked out here from the mail's own styles.

internal data class Rgba(val r: Double, val g: Double, val b: Double, val a: Double = 1.0)

private const val INK = "#4c4f69"
private const val WHITE = "#ffffff"
private val Ink = Rgba(0x4c.toDouble(), 0x4f.toDouble(), 0x69.toDouble())
private val White = Rgba(255.0, 255.0, 255.0)
private val Paper = Rgba(0xef.toDouble(), 0xf1.toDouble(), 0xf5.toDouble())

private val ColourNames: Map<String, String> =
    """
aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 black 000000
blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00
chocolate d2691e coral ff7f50 cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b
darkcyan 008b8b darkgoldenrod b8860b darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b
darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 darksalmon e9967a
darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f darkturquoise 00ced1
darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222
floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc ghostwhite f8f8ff gold ffd700 goldenrod daa520
gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 hotpink ff69b4 indianred cd5c5c indigo 4b0082
ivory fffff0 khaki f0e68c lavender e6e6fa lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6
lightcoral f08080 lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3
lightpink ffb6c1 lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899
lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 magenta ff00ff maroon 800000
mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371
mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585 midnightblue 191970
mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000
olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee
palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6
purple 800080 rebeccapurple 663399 red ff0000 rosybrown bc8f8f royalblue 4169e1 saddlebrown 8b4513 salmon fa8072
sandybrown f4a460 seagreen 2e8b57 seashell fff5ee sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd
slategray 708090 slategrey 708090 snow fffafa springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8
tomato ff6347 turquoise 40e0d0 violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00
yellowgreen 9acd32
    """.trim().split(Regex("\\s+")).chunked(2).associate { it[0] to it[1] }

private fun hex(s: String): Rgba? {
    if (!s.all { it in '0'..'9' || it in 'a'..'f' }) return null
    val full = when (s.length) {
        3, 4 -> s.map { "$it$it" }.joinToString("")
        6, 8 -> s
        else -> return null
    }
    val v = full.chunked(2).map { it.toInt(16).toDouble() }
    return Rgba(v[0], v[1], v[2], v.getOrNull(3)?.div(255) ?: 1.0)
}

private fun hsl(h: Double, s: Double, l: Double, a: Double): Rgba {
    fun f(n: Double): Double {
        val k = (n + h.mod(360.0) / 30) % 12
        return 255 * (l - s * minOf(l, 1 - l) * maxOf(-1.0, minOf(k - 3, 9 - k, 1.0)))
    }
    return Rgba(f(0.0), f(8.0), f(4.0), a)
}

private val ColourFunction = Regex("""(rgb|hsl)a?\(([^()]*)\)""")

/** A CSS colour, or null for what isn't one. */
internal fun parseColour(css: String): Rgba? {
    val c = css.trim().lowercase()
    if (c == "transparent") return Rgba(0.0, 0.0, 0.0, 0.0)
    if (c.startsWith("#")) return hex(c.drop(1))
    ColourNames[c]?.let { return hex(it) }
    val (kind, args) = ColourFunction.matchEntire(c)?.destructured ?: return null
    val parts = args.split(Regex("""[\s,/]+""")).filter { it.isNotEmpty() }
    if (parts.size !in 3..4) return null
    fun number(s: String, whole: Double) = if (s.endsWith("%")) s.dropLast(1).toDoubleOrNull()?.div(100)?.times(whole) else s.toDoubleOrNull()
    val a = (if (parts.size == 4) number(parts[3], 1.0) else 1.0) ?: return null
    if (kind == "hsl") {
        val h = parts[0].removeSuffix("deg").toDoubleOrNull() ?: return null
        fun share(s: String) = s.removeSuffix("%").toDoubleOrNull()?.div(100)?.coerceIn(0.0, 1.0)
        return hsl(h, share(parts[1]) ?: return null, share(parts[2]) ?: return null, a)
    }
    val v = parts.take(3).map { (number(it, 255.0) ?: return null).coerceIn(0.0, 255.0) }
    return Rgba(v[0], v[1], v[2], a)
}

private fun luminance(c: Rgba): Double {
    fun lin(v: Double): Double {
        val x = v / 255
        return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * lin(c.r) + 0.7152 * lin(c.g) + 0.0722 * lin(c.b)
}

/** WCAG contrast ratio between two opaque colours, 1 to 21. */
internal fun contrast(a: Rgba, b: Rgba): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/** Splits on [at] outside quotes and parentheses. */
private fun splitCss(s: String, at: Char): List<String> {
    val out = mutableListOf<String>()
    var start = 0
    var depth = 0
    var quote: Char? = null
    s.forEachIndexed { i, c ->
        when {
            quote != null -> if (c == quote) quote = null
            c == '"' || c == '\'' -> quote = c
            c == '(' || c == '[' -> depth++
            c == ')' || c == ']' -> if (depth > 0) depth--
            c == at && depth == 0 -> {
                out += s.substring(start, i)
                start = i + 1
            }
        }
    }
    out += s.substring(start)
    return out
}

private class Declaration(val name: String, val value: String, val important: Boolean)

private val Important = Regex("""\s*!\s*important\s*$""", RegexOption.IGNORE_CASE)

private fun declarations(css: String): List<Declaration> =
    splitCss(css, ';').mapNotNull { d ->
        val colon = d.indexOf(':')
        if (colon < 0) return@mapNotNull null
        val value = d.substring(colon + 1).trim()
        Declaration(d.substring(0, colon).trim().lowercase(), value.replace(Important, ""), Important.containsMatchIn(value))
    }

private class Rule(val selector: String, val declarations: List<Declaration>)

/** About how wide a phone shows the mail, for its media queries. */
private const val PHONE_WIDTH = 380.0

private val MediaFeature = Regex("""\(([^()]*)\)""")

/** Whether styles for [query] apply: a phone's screen, on light paper. */
internal fun mediaApplies(query: String): Boolean =
    query.lowercase().split(',').any { q ->
        val type = q.replace(MediaFeature, " ").split(Regex("""\s+""")).filter { it.isNotEmpty() && it != "and" && it != "only" }
        val not = type.firstOrNull() == "not"
        val screen = type.filter { it != "not" }.all { it == "screen" || it == "all" }
        val fits = MediaFeature.findAll(q).all { m ->
            val name = m.groupValues[1].substringBefore(':').trim()
            val value = m.groupValues[1].substringAfter(':', "").trim()
            val length = Regex("""([\d.]+)(px|em|rem)?""").matchEntire(value)?.let { (it.groupValues[1].toDoubleOrNull() ?: 0.0) * if (it.groupValues[2].endsWith("em")) 16 else 1 }
            when (name) {
                "max-width", "max-device-width" -> length != null && PHONE_WIDTH <= length
                "min-width", "min-device-width" -> length != null && PHONE_WIDTH >= length
                "prefers-color-scheme" -> value == "light"
                "orientation" -> value == "portrait"
                else -> name.startsWith("-webkit-") // written for phones like this one
            }
        }
        (screen && fits) != not
    }

/** The rules of a style sheet that apply, in order. */
private fun rules(css: String): List<Rule> {
    val out = mutableListOf<Rule>()
    var at = 0
    while (true) {
        val open = css.indexOf('{', at)
        if (open < 0) return out
        var end = open + 1
        var depth = 1
        while (end < css.length && depth > 0) {
            if (css[end] == '{') depth++ else if (css[end] == '}') depth--
            end++
        }
        // An @import before the rule ends with a semicolon.
        val head = css.substring(at, open).substringAfterLast(';').trim().trimStart('}').trim()
        val body = css.substring(open + 1, if (depth == 0) end - 1 else end)
        when {
            head.startsWith("@media", ignoreCase = true) -> if (mediaApplies(head.drop(6))) out += rules(body)
            head.startsWith("@supports", ignoreCase = true) -> out += rules(body)
            head.startsWith("@") -> {}
            else -> {
                val colours = declarations(body).filter { it.name == "color" || it.name.startsWith("background") }
                if (colours.isNotEmpty()) splitCss(head, ',').forEach { out += Rule(it.trim(), colours) }
            }
        }
        at = end
    }
}

/** What an element's own styles say; null where they say nothing. */
private class Look {
    var colour: Rgba? = null
    var colourWeight = -1L
    var background: Rgba? = null
    var backgroundWeight = -1L
    var image = false
    var imageWeight = -1L

    /** The colour is the parent's, also over a weaker rule that sets one. */
    var inherits = false

    fun add(d: Declaration, weight: Long) {
        val w = weight + if (d.important) 1L shl 60 else 0
        when (d.name) {
            "color" -> {
                val value = d.value.lowercase()
                val inherit = value == "inherit" || value == "unset" || value == "currentcolor"
                val c = parseColour(value)
                if ((c != null || inherit) && w >= colourWeight) {
                    colour = c
                    inherits = inherit
                    colourWeight = w
                }
            }
            "background-color" -> setBackground(parseColour(d.value) ?: return, w)
            "background-image" -> setImage(d.value, w)
            "background" -> {
                // The short form resets what it leaves out.
                val colour = splitCss(d.value.trim().replace(Regex("""\s+"""), " "), ' ').firstNotNullOfOrNull { parseColour(it) }
                setBackground(colour ?: Rgba(0.0, 0.0, 0.0, 0.0), w)
                setImage(d.value, w)
            }
        }
    }

    private fun setBackground(c: Rgba, w: Long) {
        if (w < backgroundWeight) return
        background = c
        backgroundWeight = w
    }

    private fun setImage(value: String, w: Long) {
        if (w < imageWeight) return
        image = value.contains("url(", ignoreCase = true) || value.contains("gradient(", ignoreCase = true)
        imageWeight = w
    }
}

private val Pseudo = Regex("""::?[a-zA-Z-]+(\([^()]*\))?""")

/** Ids, classes and tags of a selector, in one number that sorts like CSS does. */
private fun specificity(selector: String): Long {
    val bare = selector.replace(Regex("""\[[^]]*]"""), ".x").replace(Pseudo, ".x")
    fun count(r: String) = Regex(r).findAll(bare).count().coerceAtMost(255).toLong()
    return (count("""#[\w-]+""") shl 40) + (count("""\.[\w-]+""") shl 32) + (count("""(^|[\s>+~])[a-zA-Z][\w-]*""") shl 24)
}

private const val INLINE = 1L shl 50

/** Gives text that can't be read on the background it sits on loft's ink, or white, whichever reads better there. */
internal fun fixContrast(doc: Document, imagesOn: Boolean) {
    val looks = HashMap<Element, Look>()
    fun look(e: Element) = looks.getOrPut(e) { Look() }
    val css = doc.select("style").joinToString("\n") { it.data() }.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").replace("<!--", " ").replace("-->", " ")
    rules(css).forEachIndexed { order, rule ->
        // Mail is read before its links are touched, so :link applies and :hover doesn't.
        val selector = rule.selector.replace(Regex(""":link\b""", RegexOption.IGNORE_CASE), "")
        val found = try {
            doc.select(selector.ifEmpty { "a" })
        } catch (_: Selector.SelectorParseException) {
            return@forEachIndexed
        } catch (_: IllegalArgumentException) {
            return@forEachIndexed
        }
        val weight = specificity(rule.selector) + order + 2
        found.forEach { e -> rule.declarations.forEach { look(e).add(it, weight) } }
    }
    val inks = HashMap<Element, Rgba>()
    // Parents come before their children.
    doc.body().allElements.forEach { e ->
        val l = look(e)
        // Colours in attributes, and loft's own for links, give way to any style.
        if (e.normalName() == "a") l.add(Declaration("color", "#1e66f5", false), 1)
        if (e.normalName() == "font") attributeColour(e.attr("color"))?.let { l.add(Declaration("color", it, false), 0) }
        attributeColour(e.attr("bgcolor"))?.let { l.add(Declaration("background-color", it, false), 0) }
        if (e.attr("background").isNotBlank()) l.add(Declaration("background-image", "url()", false), 0)
        val inline = declarations(e.attr("style"))
        inline.forEach { l.add(it, INLINE) }

        val ink = (if (l.inherits) null else l.colour) ?: e.parent()?.let { inks[it] } ?: Ink
        inks[e] = ink
        if (e.textNodes().all { it.isBlank }) return@forEach
        var paper = Paper
        var n: Element? = e
        while (n != null) {
            val at = looks[n]
            if (imagesOn && at?.image == true) return@forEach
            val c = at?.background
            if (c != null && c.a > 0.5) {
                paper = c
                break
            }
            n = n.parent()
        }
        if (contrast(ink, paper) >= 3) return@forEach
        val best = if (contrast(Ink, paper) >= contrast(White, paper)) INK else WHITE
        inks[e] = if (best == INK) Ink else White
        val rest = inline.filter { it.name != "color" }.joinToString("") { ";${it.name}:${it.value}${if (it.important) " !important" else ""}" }
        e.attr("style", "color:$best !important$rest")
    }
}

/** `bgcolor` and `color` attributes may leave out the #. */
private fun attributeColour(value: String): String? {
    val v = value.trim()
    return listOf(v, "#$v").firstOrNull { v.isNotEmpty() && parseColour(it) != null }
}
