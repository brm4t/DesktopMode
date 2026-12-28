package it.brm4t.desktopmode.presentation

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.ui.hoverClickable
import it.brm4t.desktopmode.ui.theme.Fdc

/**
 * "PC remoto": Chrome Remote Desktop (remotedesktop.google.com) nel motore di FireBrowser, come una
 * web app fissa. Niente protocollo nostro: la pagina di Google fa tutto (video, audio, appunti), noi
 * aggiungiamo la finestra e "Tasti al PC", che manda al PC anche le scorciatoie del nostro desktop.
 */
object RemotePc {
    const val START_URL = "https://remotedesktop.google.com/access"

    /**
     * Web app "finta" (non sta in WebApps.list: non si modifica né si elimina dal menu dell'icona).
     * Scope = google.com: accesso, scelta del PC e sessione restano nella finestra.
     */
    val webApp = WebApp(
        id = "remote",
        name = "PC remoto",
        startUrl = START_URL,
        scopeHost = "remotedesktop.google.com",
        iconPreset = null,
    )

    /** Scelta fatta col pulsante, per finestra. Senza scelta: tasti al PC solo a schermo intero. */
    private val keysChoice = mutableStateMapOf<Int, Boolean>()

    fun newState(context: Context, controller: PresentationController): FireState =
        FireState(context, controller, webApp = webApp).apply { newTab(START_URL) }

    /** Le scorciatoie (Alt+Tab, Alt+F4, Win…) di questa finestra vanno al PC remoto? */
    fun keysToPc(w: InternalWindow): Boolean =
        keysChoice[w.id] ?: ((w.state as? FireState)?.active?.immersive == true)

    fun setKeysToPc(w: InternalWindow, on: Boolean) {
        keysChoice[w.id] = on
    }
}

/** Pulsanti di PC remoto nella barra della finestra: "Tasti al PC" e, se c'è il plugin, "Gioco". */
@Composable
fun RemotePcBarButtons(window: InternalWindow, controller: PresentationController) {
    val on = RemotePc.keysToPc(window)
    RemoteBarPill(
        label = if (on) "⌨ Tasti al PC" else "⌨ Tasti al desktop",
        active = on,
    ) { RemotePc.setKeysToPc(window, !on) }
    // Il plugin di streaming si cerca a ogni apertura della finestra (si installa a parte).
    val context = LocalContext.current
    val plugin = remember(context) { RemoteStream.isInstalled(context) }
    if (plugin) {
        RemoteBarPill(label = "🎮 Gioco dal PC", active = false) { controller.open(APP_REMOTE_GAME) }
    }
}

/** Pulsante con testo della barra: colorato quando la funzione è accesa. */
@Composable
private fun RemoteBarPill(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 3.dp)
            .height(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(if (active) Fdc.accentFill else Color(0xFF1B1D22))
            .hoverClickable(shape = RoundedCornerShape(13.dp), onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (active) Color.White else Color(0xFFD5D8DE), fontSize = 12.sp, maxLines = 1)
    }
}
