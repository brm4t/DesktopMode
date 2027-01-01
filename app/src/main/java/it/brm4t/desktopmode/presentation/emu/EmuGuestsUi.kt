package it.brm4t.desktopmode.presentation.emu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.ui.QrCode
import it.brm4t.desktopmode.web.Party

/** Testo del pulsante 👥: col numero degli amici collegati, se ce ne sono. */
fun EmuGuests.chipLabel(): String = connectedCount.takeIf { it > 0 }?.let { "👥 $it" } ?: "👥 Amici"

/**
 * Riquadro 👥 Amici (sul monitor in alto a destra, sul telefono al centro): QR, indirizzo e codice per
 * chi non riesce a inquadrarlo, e i giocatori (tu, i controller, gli amici, i liberi). Resta aperto
 * finché non si chiude: gli amici hanno il tempo di inquadrarlo. [wide] = QR a sinistra e elenco a
 * destra (telefono in orizzontale, poco alto).
 */
@Composable
fun EmuGuestsPanel(guests: EmuGuests, modifier: Modifier = Modifier, wide: Boolean = false) {
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xF212141B))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(16.dp))
            // Tocchi e clic sul riquadro restano suoi (non arrivano alla TV dietro).
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(14.dp),
    ) {
        val qr: @Composable () -> Unit = {
            val url = Party.qrUrl
            if (url != null && guests.error == null) QrCode(url, Modifier.size(if (wide) 150.dp else 124.dp))
        }
        val list: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in 0 until guests.maxPlayers) PlayerRow(guests, p)
                if (guests.waitingCount() > 0) {
                    Text("${guests.waitingCount()} in attesa di un giocatore libero", color = Color(0xFF8A90A0), fontSize = 12.sp)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("👥 Amici", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF242833)).clickable { guests.closePanel() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) { Text("✕", color = Color(0xFFDDE1EA), fontSize = 13.sp) }
            }
            val err = guests.error
            when {
                err != null -> Text(err, color = Color(0xFFFFD08A), fontSize = 13.sp)
                Party.address == null -> Text(
                    "Nessuna rete: collega il telefono a un Wi‑Fi (o accendi l'hotspot) e fai collegare gli amici alla stessa rete.",
                    color = Color(0xFFFFD08A), fontSize = 13.sp,
                )
                wide -> Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    qr()
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AddressText()
                        list()
                    }
                }
                else -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        qr()
                        Column(Modifier.weight(1f)) {
                            Text("Inquadra il QR col telefono (stessa rete Wi‑Fi) oppure apri", color = Color(0xFFC9CDD6), fontSize = 12.sp)
                            AddressText()
                        }
                    }
                    list()
                    Text("Chi esce ritrova il suo giocatore se rientra entro un minuto.", color = Color(0xFF8A90A0), fontSize = 11.sp)
                }
            }
        }
    }
}

/** Icona 👥 tra quelle ai lati sul telefono, col numero degli amici collegati nel pallino verde. */
@Composable
fun EmuGuestsIcon(guests: EmuGuests) {
    Box {
        EmuSideIcon("👥", "Amici", active = guests.panelOpen) { guests.toggle() }
        val n = guests.connectedCount
        if (n > 0) {
            Box(
                Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(9.dp)).background(Color(0xFF22C55E))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) { Text("$n", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

/** Riquadro 👥 sul telefono, sopra i comandi: sfondo scurito, un tocco fuori lo chiude. */
@Composable
fun EmuGuestsPhoneOverlay(guests: EmuGuests) {
    if (!guests.panelOpen) return
    Box(
        Modifier.fillMaxSize().background(Color(0x88000000)).pointerInput(guests) {
            detectTapGestures { guests.closePanel() }
        }.safeDrawingPadding().padding(horizontal = 72.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        EmuGuestsPanel(guests, Modifier.fillMaxWidth(), wide = true)
    }
}

@Composable
private fun AddressText() {
    Text(Party.address.orEmpty(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    Text("codice ${Party.code}", color = Color(0xFFC9CDD6), fontSize = 13.sp)
}

private fun EmuGuests.waitingCount() = Party.waiting + players.count { it.seat !in assigned }

/** Riga di un giocatore: chi lo usa (tu, un controller, un amico) o "libero". */
@Composable
private fun PlayerRow(guests: EmuGuests, player: Int) {
    val friend = guests.players.firstOrNull { guests.assigned[it.seat] == player }
    val controller = guests.controllers[player]
    val (name, side) = when {
        friend != null -> friend.name to (if (friend.connected) (if (friend.rtt >= 0) "${friend.rtt} ms" else "") else "scollegato")
        player == 0 -> guests.hostName to (controller ?: "telefono")
        controller != null -> controller to "controller"
        else -> null to ""
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF1E222C))
            .padding(horizontal = 9.dp, vertical = 6.dp)
            .alpha(if (friend != null && !friend.connected) 0.55f else 1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Giocatore ${player + 1}", color = Color(0xFF9AA0AA), fontSize = 13.sp, modifier = Modifier.width(86.dp))
        if (friend != null) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(android.graphics.Color.parseColor(EmuGuests.playerColor(player)))))
        }
        Text(
            name ?: "libero",
            color = if (name == null) Color(0xFF6F7583) else Color.White,
            fontStyle = if (name == null) FontStyle.Italic else FontStyle.Normal,
            fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        if (side.isNotEmpty()) Text(side, color = Color(0xFF9AA0AA), fontSize = 11.sp, maxLines = 1)
    }
}
