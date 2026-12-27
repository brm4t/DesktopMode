package it.brm4t.desktopmode.ai

import org.json.JSONObject
import java.net.URLDecoder
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Parte pura degli strumenti internet dell'Assistente ([AiTools]): testo dalle pagine HTML,
 * risultati di DuckDuckGo, testo delle previsioni. Niente classi Android: si prova sul PC.
 *
 * Tutto quello che va al modello è tagliato corto: la sua memoria è piccola (vedi
 * [ChatTurns.MAX_CONTEXT_CHARS]) e i risultati degli strumenti restano nella conversazione.
 */
internal object WebText {

    // --- Pagine HTML → testo ---

    private val DROP_BLOCKS = Regex(
        "<(script|style|noscript|svg|template|iframe|head|nav|footer|aside|form|button|select)\\b[^>]*>.*?</\\1\\s*>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val COMMENTS = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val LINE_BREAKS = Regex("<(br|/p|/div|/li|/h[1-6]|/tr|/section|/article|/blockquote|/pre|/dt|/dd)\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val LIST_ITEM = Regex("<li\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val TAGS = Regex("<[^>]*>")
    private val TITLE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** Titolo della pagina (vuoto se manca). */
    fun title(html: String): String =
        TITLE.find(html)?.groupValues?.get(1)?.let { clean(decodeEntities(it)) }.orEmpty()

    /**
     * Il testo leggibile di una pagina: senza script, menu e piè di pagina, a righe. Se la pagina
     * ha un `<article>` o un `<main>` abbastanza lungo si tiene solo quello (il resto è cornice).
     */
    fun htmlToText(html: String): String {
        val noComments = COMMENTS.replace(html, " ")
        val body = sequenceOf("article", "main")
            .mapNotNull { tag -> section(noComments, tag) }
            .firstOrNull { plain(it).length >= 400 }
            ?: noComments
        return plain(body)
    }

    private fun section(html: String, tag: String): String? {
        val start = Regex("<$tag\\b[^>]*>", RegexOption.IGNORE_CASE).find(html) ?: return null
        val end = html.lastIndexOf("</$tag", ignoreCase = true)
        return if (end > start.range.last) html.substring(start.range.last + 1, end) else null
    }

    private fun plain(html: String): String {
        var s = DROP_BLOCKS.replace(html, " ")
        s = LINE_BREAKS.replace(s, "\n")
        s = LIST_ITEM.replace(s, "\n• ")
        s = TAGS.replace(s, " ")
        s = decodeEntities(s)
        return s.lineSequence()
            .map { clean(it) }
            .filter { it.isNotEmpty() && it != "•" }
            .joinToString("\n")
    }

    /** Spazi (anche quelli "duri") ridotti a uno solo, senza spazi ai bordi. */
    private fun clean(s: String): String = s.replace(Regex("[\\s\\u00A0]+"), " ").trim()

    private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "egrave" to "è", "eacute" to "é", "agrave" to "à", "aacute" to "á", "igrave" to "ì", "iacute" to "í",
        "ograve" to "ò", "oacute" to "ó", "ugrave" to "ù", "uacute" to "ú", "Egrave" to "È", "Eacute" to "É",
        "Agrave" to "À", "Ograve" to "Ò", "Ugrave" to "Ù", "Igrave" to "Ì", "ccedil" to "ç", "ntilde" to "ñ",
        "auml" to "ä", "ouml" to "ö", "uuml" to "ü", "szlig" to "ß",
        "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "laquo" to "«", "raquo" to "»",
        "hellip" to "…", "ndash" to "–", "mdash" to "—", "euro" to "€", "deg" to "°", "middot" to "·",
        "copy" to "©", "reg" to "®", "times" to "×", "bull" to "•",
    )

    fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let(::codePoint)
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::codePoint)
            else -> NAMED[e]
        } ?: m.value
    }

    private fun codePoint(cp: Int): String? =
        if (cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else null

    /** Taglia a [max] caratteri, a fine frase o parola se si può, con "…" se ha tagliato. */
    fun clip(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.substring(0, max)
        val sentence = maxOf(cut.lastIndexOf(". "), cut.lastIndexOf('\n'))
        val at = when {
            sentence > max * 2 / 3 -> sentence + 1
            cut.lastIndexOf(' ') > max * 2 / 3 -> cut.lastIndexOf(' ')
            else -> max
        }
        return cut.substring(0, at).trimEnd() + " …"
    }

    // --- DuckDuckGo (versione HTML) ---

    data class SearchResult(val title: String, val url: String, val snippet: String)

    private val RESULT_LINK = Regex("<a\\b[^>]*class=\"[^\"]*\\bresult__a\\b[^\"]*\"[^>]*>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SNIPPET = Regex("<(?:a|div|td)\\b[^>]*class=\"[^\"]*\\bresult__snippet\\b[^\"]*\"[^>]*>(.*?)</(?:a|div|td)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HREF = Regex("\\bhref=\"([^\"]*)\"", RegexOption.IGNORE_CASE)

    /**
     * I risultati della pagina di DuckDuckGo (html.duckduckgo.com): titolo, indirizzo vero (non il
     * rimando di DuckDuckGo) e riassunto. Le pubblicità (rimandi a y.js) si saltano.
     */
    fun duckResults(html: String, max: Int = 5): List<SearchResult> {
        val links = RESULT_LINK.findAll(html).toList()
        val out = mutableListOf<SearchResult>()
        for ((i, m) in links.withIndex()) {
            if (out.size >= max) break
            val tag = html.substring(m.range.first, html.indexOf('>', m.range.first) + 1)
            val url = realUrl(HREF.find(tag)?.groupValues?.get(1) ?: continue) ?: continue
            val end = if (i + 1 < links.size) links[i + 1].range.first else html.length
            val snippet = SNIPPET.find(html.substring(m.range.last + 1, end))?.groupValues?.get(1).orEmpty()
            val title = clean(decodeEntities(TAGS.replace(m.groupValues[1], "")))
            if (title.isEmpty() || out.any { it.url == url }) continue
            out += SearchResult(title, url, clip(clean(decodeEntities(TAGS.replace(snippet, " "))), 300))
        }
        return out
    }

    /** "//duckduckgo.com/l/?uddg=https%3A…&rut=…" → "https://…"; null per pubblicità e indirizzi strani. */
    fun realUrl(href: String): String? {
        val h = decodeEntities(href)
        if ("duckduckgo.com/y.js" in h || "ad_provider=" in h) return null
        val uddg = Regex("[?&]uddg=([^&]+)").find(h)?.groupValues?.get(1)
        val url = if (uddg != null) runCatching { URLDecoder.decode(uddg, "UTF-8") }.getOrNull() ?: return null else h
        return url.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    /** La pagina di DuckDuckGo è una verifica anti-robot invece dei risultati. */
    fun duckBlocked(html: String): Boolean =
        "anomaly-modal" in html || "challenge-form" in html || "/anomaly.js" in html

    // --- Meteo (Open-Meteo) ---

    /** Codici meteo WMO di Open-Meteo, in parole. */
    fun weatherText(code: Int): String = when (code) {
        0 -> "sereno"
        1 -> "prevalentemente sereno"
        2 -> "parzialmente nuvoloso"
        3 -> "coperto"
        45, 48 -> "nebbia"
        51 -> "pioggerella debole"
        53 -> "pioggerella"
        55 -> "pioggerella fitta"
        56, 57 -> "pioggerella gelata"
        61 -> "pioggia debole"
        63 -> "pioggia"
        65 -> "pioggia forte"
        66, 67 -> "pioggia gelata"
        71 -> "neve debole"
        73 -> "neve"
        75 -> "neve forte"
        77 -> "nevischio"
        80 -> "rovesci deboli"
        81 -> "rovesci"
        82 -> "rovesci violenti"
        85, 86 -> "rovesci di neve"
        95 -> "temporale"
        96, 99 -> "temporale con grandine"
        else -> "tempo non classificato"
    }

    /** "oggi", "domani", altrimenti "lunedì 29 dicembre". */
    fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "oggi (${dayName(day)})"
        today.plusDays(1) -> "domani (${dayName(day)})"
        else -> dayName(day)
    }

    private fun dayName(day: LocalDate): String {
        val it = Locale.ITALIAN
        return "${day.dayOfWeek.getDisplayName(TextStyle.FULL, it)} ${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.FULL, it)}"
    }

    /**
     * Le previsioni di Open-Meteo ([forecast], la risposta di /v1/forecast) come testo breve per
     * il modello. I giorni sono già "oggi"/"domani": il modello non deve fare conti con le date.
     */
    fun forecastText(place: String, forecast: JSONObject, today: LocalDate): String = buildString {
        append("Località: ").append(place).append('\n')
        forecast.optJSONObject("current")?.let { c ->
            append("Adesso: ").append(num(c, "temperature_2m")).append(" °C")
            if (c.has("apparent_temperature")) append(" (percepiti ").append(num(c, "apparent_temperature")).append(" °C)")
            append(", ").append(weatherText(c.optInt("weather_code", -1)))
            if (c.has("wind_speed_10m")) append(", vento ").append(num(c, "wind_speed_10m")).append(" km/h")
            append('\n')
        }
        val d = forecast.optJSONObject("daily") ?: return@buildString
        val days = d.optJSONArray("time") ?: return@buildString
        for (i in 0 until days.length()) {
            val day = runCatching { LocalDate.parse(days.getString(i)) }.getOrNull() ?: continue
            append(dayLabel(day, today)).append(": ")
            append(weatherText(d.optJSONArray("weather_code")?.optInt(i, -1) ?: -1))
            append(", min ").append(arr(d, "temperature_2m_min", i)).append(" °C")
            append(", max ").append(arr(d, "temperature_2m_max", i)).append(" °C")
            d.optJSONArray("precipitation_probability_max")?.takeIf { !it.isNull(i) }?.let {
                append(", probabilità di pioggia ").append(it.optInt(i)).append('%')
            }
            d.optJSONArray("precipitation_sum")?.takeIf { !it.isNull(i) }?.optDouble(i)?.takeIf { it > 0.0 }?.let {
                append(", ").append(fmt(it)).append(" mm")
            }
            d.optJSONArray("wind_speed_10m_max")?.takeIf { !it.isNull(i) }?.let {
                append(", vento fino a ").append(fmt(it.optDouble(i))).append(" km/h")
            }
            append('\n')
        }
    }.trimEnd()

    private fun num(o: JSONObject, key: String) = fmt(o.optDouble(key))
    private fun arr(o: JSONObject, key: String, i: Int) = fmt(o.optJSONArray(key)?.optDouble(i) ?: Double.NaN)

    /** Un decimale al massimo, virgola italiana; "?" se manca. */
    private fun fmt(v: Double): String = when {
        v.isNaN() -> "?"
        v == Math.rint(v) -> v.toLong().toString()
        else -> String.format(Locale.ITALY, "%.1f", v)
    }

    /** "Milano, Lombardia, Italia" dal primo risultato della ricerca località di Open-Meteo. */
    fun placeLabel(geo: JSONObject): String =
        listOf("name", "admin1", "country").map { geo.optString(it) }.filter { it.isNotBlank() }.distinct().joinToString(", ")
}
