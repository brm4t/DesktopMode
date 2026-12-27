package it.brm4t.desktopmode.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlocksTest {

    private val reply = """
        Ecco il timer:

        ```html
        <!doctype html>
        <html><head><title>Timer &amp; sveglia</title></head>
        <body></body></html>
        ```

        E i dati:
        ```csv
        a,b
        1,2
        ```
    """.trimIndent()

    @Test
    fun blocchi() {
        val b = CodeBlocks.extract(reply)
        assertEquals(2, b.size)
        assertEquals("html", b[0].lang)
        assertTrue(b[0].isHtml)
        assertTrue(b[0].closed)
        assertEquals(3, b[0].lines)
        assertTrue(b[0].code.startsWith("<!doctype html>"))
        assertEquals(CodeBlocks.Block("csv", "a,b\n1,2", true), b[1])
        assertFalse(b[1].isHtml)
    }

    @Test
    fun bloccoNonChiuso() {
        val b = CodeBlocks.extract("Testo\n```js\nlet a = 1;\nlet b")
        assertEquals(listOf(CodeBlocks.Block("js", "let a = 1;\nlet b", false)), b)
        assertEquals(emptyList<CodeBlocks.Block>(), CodeBlocks.extract("niente codice"))
    }

    @Test
    fun htmlSenzaLingua() {
        val b = CodeBlocks.extract("```\n<!DOCTYPE html>\n<p>x</p>\n```").single()
        assertTrue(b.isHtml)
        assertEquals("html", CodeBlocks.extension(b))
        assertEquals("txt", CodeBlocks.extension(CodeBlocks.Block("", "ciao", true)))
        assertEquals("py", CodeBlocks.extension(CodeBlocks.Block("python", "x", true)))
    }

    @Test
    fun nomiDeiFile() {
        val html = CodeBlocks.extract(reply)[0]
        assertEquals("Timer & sveglia", CodeBlocks.baseName(html, "Assistente"))
        assertEquals("Assistente", CodeBlocks.baseName(CodeBlocks.Block("csv", "a", true), "Assistente"))
        assertEquals("a_b_c", CodeBlocks.safeName("a/b:c"))
        assertEquals("nascosto", CodeBlocks.safeName("..nascosto."))
        val taken = setOf("x.txt", "x (2).txt")
        assertEquals("x (3).txt", CodeBlocks.uniqueName("x", "txt") { it in taken })
        assertEquals("y.txt", CodeBlocks.uniqueName("y", "txt") { it in taken })
    }

    @Test
    fun codiceNascosto() {
        val shown = CodeBlocks.collapse(reply) { "[${it.lang} ${it.lines}]" }
        assertEquals("Ecco il timer:\n\n[html 3]\n\nE i dati:\n[csv 2]", shown)
        assertEquals("senza codice", CodeBlocks.collapse("senza codice") { "x" })
    }

    @Test
    fun richiestaDiCorrezione() {
        val one = MiniAppPrompt.fixRequest(listOf("ReferenceError: x is not defined (riga 12)"))
        assertTrue("questo errore" in one)
        assertTrue("- ReferenceError: x is not defined (riga 12)\n" in one)
        val many = MiniAppPrompt.fixRequest((1..9).map { "e$it" })
        assertTrue("questi errori" in many)
        assertFalse("e6" in many)
    }

    @Test
    fun segnalazioneDiUnDifetto() {
        val msg = MiniAppPrompt.defectRequest("  parte da 5 ore invece di 5 minuti \n")
        assertTrue("«parte da 5 ore invece di 5 minuti»" in msg)
        assertTrue("file completo" in msg)
    }

    @Test
    fun tipoDiChatSalvato() {
        val chat = SavedChat(ChatInfo(5, "t", 7, 1, ChatKind.MINIAPP), listOf(ChatTurn(true, "ciao")))
        assertEquals(ChatKind.MINIAPP, ChatFiles.decode(ChatFiles.encode(chat))?.info?.kind)
        // Le chat salvate prima non hanno "kind": sono chat normali.
        assertEquals(ChatKind.CHAT, ChatFiles.decode("""{"id":1,"turns":[{"u":true,"t":"x"}]}""")?.info?.kind)
    }
}
