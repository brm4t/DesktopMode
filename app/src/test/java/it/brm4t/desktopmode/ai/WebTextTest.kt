package it.brm4t.desktopmode.ai

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WebTextTest {

    @Test
    fun testoDaUnaPagina() {
        val html = """
            <html><head><title>Ricetta &amp; consigli</title><style>p{color:red}</style></head>
            <body><nav><a href="/">Home</a> Menu</nav>
            <script>var x = "<p>non io</p>";</script>
            <h1>Pasta e fagioli</h1><p>Un piatto&nbsp;povero, buonissimo.<br>Seconda riga &egrave; qui &#233; &#x2014; fine.</p>
            <ul><li>Fagioli</li><li>Pasta</li></ul>
            <!-- commento <p>nascosto</p> -->
            <footer>Copyright</footer></body></html>
        """.trimIndent()
        assertEquals("Ricetta & consigli", WebText.title(html))
        val text = WebText.htmlToText(html)
        assertEquals(
            "Pasta e fagioli\nUn piatto povero, buonissimo.\nSeconda riga è qui é — fine.\n• Fagioli\n• Pasta",
            text,
        )
    }

    @Test
    fun articoloPrimaDellaCornice() {
        val long = "Testo dell'articolo. ".repeat(30)
        val html = "<body><div>Pubblicità e menu</div><article><p>$long</p></article><div>Altro</div></body>"
        val text = WebText.htmlToText(html)
        assertFalse("Pubblicità" in text)
        assertTrue(text.startsWith("Testo dell'articolo."))
        // Articolo troppo corto: è un riquadro, si tiene tutta la pagina.
        val short = "<body><div>Corpo vero della pagina</div><article>Breve</article></body>"
        assertTrue("Corpo vero" in WebText.htmlToText(short))
    }

    @Test
    fun entitaSconosciuteRestano() {
        assertEquals("a &foo; b &#0; c", WebText.decodeEntities("a &foo; b &#0; c"))
        assertEquals("«ciao» €", WebText.decodeEntities("&laquo;ciao&raquo; &euro;"))
    }

    @Test
    fun taglio() {
        assertEquals("corto", WebText.clip("corto", 10))
        val s = "Prima frase lunga quanto basta. Seconda frase che non ci sta."
        assertEquals("Prima frase lunga quanto basta. …", WebText.clip(s, 40))
        assertEquals("Prima frase lunga quanto basta. Seconda …", WebText.clip(s, 45))
        assertEquals("abcdefghij …", WebText.clip("abcdefghijklmnop", 10))
    }

    @Test
    fun risultatiDuckDuckGo() {
        val html = """
            <div class="result results_links results_links_deep result--ad">
              <a rel="nofollow" class="result__a" href="https://duckduckgo.com/y.js?ad_provider=bing&amp;u3=x">Pubblicità</a>
              <a class="result__snippet" href="x">Compra ora</a>
            </div>
            <div class="result results_links results_links_deep web-result">
              <h2 class="result__title"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.example.it%2Fmeteo%3Fa%3D1&amp;rut=abc">Meteo <b>Milano</b> &amp; dintorni</a></h2>
              <a class="result__snippet" href="//duckduckgo.com/l/?uddg=x">Previsioni per <b>domani</b>: sole.</a>
            </div>
            <div class="result results_links results_links_deep web-result">
              <a rel="nofollow" class="result__a" href="https://altro.org/pagina">Altro sito</a>
            </div>
        """.trimIndent()
        val r = WebText.duckResults(html)
        assertEquals(2, r.size)
        assertEquals(WebText.SearchResult("Meteo Milano & dintorni", "https://www.example.it/meteo?a=1", "Previsioni per domani : sole."), r[0])
        // Il secondo non ha riassunto: non deve prendere quello di un altro risultato.
        assertEquals(WebText.SearchResult("Altro sito", "https://altro.org/pagina", ""), r[1])
        assertFalse(WebText.duckBlocked(html))
        assertTrue(WebText.duckBlocked("<div class=\"anomaly-modal\">"))
    }

    @Test
    fun indirizziDuckDuckGo() {
        assertEquals("https://a.it/x y", WebText.realUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Fa.it%2Fx%20y&rut=1"))
        assertNull(WebText.realUrl("https://duckduckgo.com/y.js?ad_provider=x"))
        assertNull(WebText.realUrl("javascript:alert(1)"))
        assertNull(WebText.realUrl("//duckduckgo.com/l/?uddg=file%3A%2F%2F%2Fetc"))
    }

    @Test
    fun giorni() {
        val today = LocalDate.of(2026, 12, 27)
        assertEquals("oggi (domenica 27 dicembre)", WebText.dayLabel(today, today))
        assertEquals("domani (lunedì 28 dicembre)", WebText.dayLabel(today.plusDays(1), today))
        assertEquals("venerdì 1 gennaio", WebText.dayLabel(LocalDate.of(2027, 1, 1), today))
        assertEquals("Oggi è domenica 27 dicembre 2026.", AiText.today(today))
    }

    @Test
    fun previsioni() {
        val json = JSONObject(
            """
            {"current":{"temperature_2m":7.4,"apparent_temperature":5.0,"weather_code":3,"wind_speed_10m":11.2},
             "daily":{"time":["2026-12-27","2026-12-28"],"weather_code":[3,61],
                      "temperature_2m_max":[9.0,8.25],"temperature_2m_min":[2.1,4.0],
                      "precipitation_probability_max":[5,80],"precipitation_sum":[0.0,6.3],
                      "wind_speed_10m_max":[14.0,22.5]}}
            """.trimIndent(),
        )
        val text = WebText.forecastText("Milano, Lombardia, Italia", json, LocalDate.of(2026, 12, 27))
        assertEquals(
            "Località: Milano, Lombardia, Italia\n" +
                "Adesso: 7,4 °C (percepiti 5 °C), coperto, vento 11,2 km/h\n" +
                "oggi (domenica 27 dicembre): coperto, min 2,1 °C, max 9 °C, probabilità di pioggia 5%, vento fino a 14 km/h\n" +
                "domani (lunedì 28 dicembre): pioggia debole, min 4 °C, max 8,3 °C, probabilità di pioggia 80%, 6,3 mm, vento fino a 22,5 km/h",
            text,
        )
        assertEquals("Roma, Lazio, Italia", WebText.placeLabel(JSONObject("""{"name":"Roma","admin1":"Lazio","country":"Italia"}""")))
        assertEquals("Monaco", WebText.placeLabel(JSONObject("""{"name":"Monaco","admin1":"","country":"Monaco"}""")))
    }

    @Test
    fun chatConStrumenti() {
        val turns = listOf(ChatTurn(true, "Meteo?"), ChatTurn(false, "Piove.", listOf("☁ Meteo · Milano")))
        assertEquals(turns, ChatTurns.decode(ChatTurns.encode(turns)))
        // Le chat salvate prima non hanno "s".
        assertEquals(listOf(ChatTurn(false, "ok")), ChatTurns.decode("""[{"u":false,"t":"ok"}]"""))
    }
}
