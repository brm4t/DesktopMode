package it.brm4t.desktopmode.desktop

/**
 * Cosa c'è sotto il cursore, per decidere se nasconderlo (Internal Apps). Logica pura: niente
 * classi Android, così si prova con i test unitari.
 */
internal data class CursorSpot(
    /** Finestra in primo piano a schermo intero (video del browser, Lettore, Curva). */
    val immersive: Boolean = false,
    /** Video del Lettore in riproduzione, anche in finestra. */
    val playingVideo: Boolean = false,
    /** La pagina del browser sotto il cursore ha chiesto `cursor: none`. */
    val pageHidesPointer: Boolean = false,
)

/**
 * true se il cursore va nascosto. [enabled] = impostazione "Nascondi sopra i video", [idle] =
 * fermo da qualche secondo. La pagina che chiede `cursor: none` vale subito (si comporta come
 * Chrome sul PC: è lei che decide quando, di solito dopo un po' che il mouse è fermo); il video a
 * schermo intero e quello del Lettore solo col cursore fermo.
 */
internal fun shouldHideCursor(enabled: Boolean, idle: Boolean, spot: CursorSpot): Boolean =
    enabled && (spot.pageHidesPointer || idle && (spot.immersive || spot.playingVideo))

/** true se il punto ([x], [y]) sta nel rettangolo [left], [top], [right], [bottom] (bordo destro/basso escluso). */
internal fun inRect(x: Float, y: Float, left: Float, top: Float, right: Float, bottom: Float): Boolean =
    x >= left && x < right && y >= top && y < bottom
