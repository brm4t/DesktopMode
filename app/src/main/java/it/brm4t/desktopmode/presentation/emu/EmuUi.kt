package it.brm4t.desktopmode.presentation.emu

import android.content.Context
import android.content.Intent
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import it.brm4t.desktopmode.desktop.CursorController
import it.brm4t.desktopmode.presentation.InternalWindow
import it.brm4t.desktopmode.presentation.PresentationController

// ---------------------------------------------------------------- Finestra sul monitor

/**
 * Finestra di un emulatore: elenco dei giochi o partita, pannello 🎮 Comandi a destra, avvisi in alto.
 * [screenChips] = pulsanti in più nella barra della partita (in finestra e in alto a schermo intero),
 * [tvOverlay] = cose sopra la TV (WeYou: tastiera del gioco), [onTvPointer] = clic e tocchi sull'immagine
 * (WeYou: touchscreen del GamePad; null = niente), [aspect] = proporzioni della TV,
 * [panelExtra] = sezioni in più del pannello Comandi.
 */
@Composable
fun EmuWindow(
    state: EmuState<*>,
    window: InternalWindow,
    controller: PresentationController,
    cursor: CursorController,
    onSettings: () -> Unit,
    aspect: Float = 16f / 9f,
    screenChips: @Composable RowScope.(inTopBar: Boolean) -> Unit = {},
    tvOverlay: @Composable BoxScope.() -> Unit = {},
    onTvPointer: ((down: Boolean, x: Float, y: Float) -> Unit)? = null,
    panelExtra: @Composable ColumnScope.() -> Unit = {},
) {
    // Cursore di questa plancia (sul telefono non è quello dei monitor): lo muove il modo Mouse.
    SideEffect {
        state.cursor = cursor
        state.openStartMenu = { controller.toggleWindows(controller.screenOf(window)) }
    }
    LaunchedEffect(state.current, state.phase) {
        window.title = state.current?.takeIf { state.phase != EmuState.Phase.LIBRARY }?.let { "${state.title} – ${it.name}" } ?: state.title
    }
    // Finestra in secondo piano, menu Start o notifiche sopra: i controller tornano al desktop.
    val foreground = controller.isForeground(window)
    LaunchedEffect(foreground) { if (!foreground) state.padStateGone() }

    Box(Modifier.fillMaxSize().background(Color(0xFF0E1016))) {
        when (state.phase) {
            EmuState.Phase.LIBRARY -> EmuLibrary(state, onSettings)
            else -> EmuScreen(state, aspect, screenChips, tvOverlay, onTvPointer)
        }
        // 👥 Amici: in alto a destra sopra il gioco, che continua (sotto la barra in alto a schermo intero).
        if (state.guests.panelOpen && state.running) {
            EmuGuestsPanel(
                state.guests,
                Modifier.align(Alignment.TopEnd).padding(top = if (state.immersive) 64.dp else 56.dp, end = 16.dp, start = 16.dp).widthIn(max = 300.dp),
            )
        }
        if (state.controlsOpen) {
            // Sfondo scurito: un tocco o clic fuori dal pannello lo chiude.
            Box(
                Modifier.fillMaxSize().background(Color(0x55000000)).pointerInput(state) {
                    detectTapGestures { state.closeControls() }
                },
            )
            EmuControlsPanel(state, Modifier.align(Alignment.CenterEnd), panelExtra)
        }
        state.hint?.let { h ->
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = 16.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) { Text(h, color = Color.White, fontSize = 14.sp) }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun EmuLibrary(state: EmuState<*>, onSettings: () -> Unit) = androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    // Stretta (telefono in verticale): titolo sopra e pulsanti sotto, che vanno a capo; giochi più piccoli.
    val narrow = maxWidth < 600.dp
    Column(Modifier.fillMaxSize().padding(if (narrow) 14.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val title: @Composable () -> Unit = {
            Column {
                Text(state.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(state.subtitle, color = Color(0xFF9AA0AC), fontSize = 13.sp)
            }
        }
        val chips: @Composable () -> Unit = {
            EmuChip("↻ Aggiorna") { state.refreshGames() }
            EmuChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
            EmuChip(if (narrow) "⚙ Impostazioni" else "⚙ Impostazioni (sul telefono)", onClick = onSettings)
        }
        if (narrow) {
            title()
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { chips() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { title() }
                chips()
            }
        }
        state.problem?.let { p ->
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A1F12))
                    .padding(14.dp),
            ) { Text(p, color = Color(0xFFFFD08A), fontSize = 15.sp) }
        }
        when {
            state.loadingGames -> Text("Cerco i giochi…", color = Color(0xFFB8BCC8), fontSize = 15.sp)
            state.games.isEmpty() && state.problem == null ->
                Text("Nessun gioco trovato nelle cartelle scelte. Aggiungile dalle impostazioni di ${state.title} (⚙).", color = Color(0xFFB8BCC8), fontSize = 15.sp)
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(if (narrow) 140.dp else 170.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 14.dp),
            ) {
                items(state.games, key = { it.id }) { g -> EmuGameCard(g) { state.play(g) } }
            }
        }
    }
}

@Composable
private fun EmuGameCard(game: EmuGame, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xFF1A1D25))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF262A34)), contentAlignment = Alignment.Center) {
            val icon = game.icon
            if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.fillMaxSize())
            else Text("🎮", fontSize = 40.sp)
        }
        Text(game.name, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (game.detail.isNotEmpty()) Text(game.detail, color = Color(0xFF8A90A0), fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
fun EmuChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF242833)).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        // Sempre su una riga: schiacciato in una barra piena, il testo andava a capo lettera per lettera.
        Text(label, color = Color(0xFFDDE1EA), fontSize = 14.sp, maxLines = 1, softWrap = false)
    }
}

/** Partita: la TV al centro, barra dei comandi in finestra, errori sopra. */
@Composable
private fun EmuScreen(
    state: EmuState<*>,
    aspect: Float,
    screenChips: @Composable RowScope.(inTopBar: Boolean) -> Unit,
    tvOverlay: @Composable BoxScope.() -> Unit,
    onTvPointer: ((Boolean, Float, Float) -> Unit)?,
) {
    Column(Modifier.fillMaxSize()) {
        if (!state.fullscreen || state.phase != EmuState.Phase.RUNNING) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF15171E)).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(state.current?.name.orEmpty(), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.running) {
                    // Testi brevi: le scorciatoie (F11…) le dice l'avviso all'avvio della partita.
                    EmuChip("⛶ Intero") { state.fullscreen = true }
                    screenChips(false)
                    EmuChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
                    EmuChip(state.guests.chipLabel()) { state.guests.toggle() }
                }
                EmuChip(if (state.phase == EmuState.Phase.ERROR) "← Giochi" else "✕ Chiudi") { state.closeGame() }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
            if (state.phase != EmuState.Phase.ERROR) {
                Box(Modifier.aspectRatio(aspect)) {
                    key(state.tvOnSurfaceView) { EmuSurface(surfaceView = state.tvOnSurfaceView, state = state) }
                    Box(
                        Modifier.fillMaxSize().pointerInput(state) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val p = ev.changes.firstOrNull() ?: continue
                                    // Barra in alto aperta: il tocco (o clic) fuori la chiude e basta.
                                    if (ev.type == PointerEventType.Press && state.topBar) {
                                        state.hideTopBarNow()
                                        ev.changes.forEach { it.consume() }
                                        continue
                                    }
                                    val handler = onTvPointer ?: continue
                                    if (ev.type == PointerEventType.Press || ev.type == PointerEventType.Release ||
                                        (ev.type == PointerEventType.Move && p.pressed)
                                    ) {
                                        handler(p.pressed, p.position.x, p.position.y)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        },
                    )
                }
            }
            if (state.phase != EmuState.Phase.RUNNING) {
                Text(
                    state.message.orEmpty(),
                    color = if (state.phase == EmuState.Phase.ERROR) Color(0xFFFFB4A8) else Color.White,
                    fontSize = 17.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(30.dp),
                )
            }
            if (state.immersive) EmuTopBar(state, Modifier.align(Alignment.TopCenter), screenChips)
            tvOverlay()
        }
    }
}

/**
 * Barra a schermo intero: compare col cursore sul bordo in alto (come Sunflower), con LB in modo
 * Mouse o con tre dita ↑ sul desktop del telefono. Resta finché il cursore ci sta sopra.
 */
@Composable
private fun EmuTopBar(state: EmuState<*>, modifier: Modifier, screenChips: @Composable RowScope.(inTopBar: Boolean) -> Unit) {
    Box(
        modifier.fillMaxWidth().pointerInput(state) {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    // Solo il cursore la tiene: col dito non arriva mai l'uscita e la barra restava per sempre
                    // (col tocco se ne va da sola dopo qualche secondo, o toccando fuori).
                    if (ev.changes.firstOrNull()?.type == PointerType.Touch) continue
                    when (ev.type) {
                        PointerEventType.Enter, PointerEventType.Move -> state.holdTopBar(true)
                        PointerEventType.Exit -> state.holdTopBar(false)
                    }
                }
            }
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (!state.topBar) {
            // Striscia invisibile sul bordo: avvicinandosi col cursore la barra compare.
            Box(Modifier.fillMaxWidth().height(14.dp))
        } else {
            Row(
                Modifier.padding(top = 10.dp, start = 16.dp, end = 16.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE61A1D25))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Nome corto e pulsanti brevi: prima la barra non ci stava in una riga.
                // Il nome è l'unico che si accorcia (weight senza riempire): i pulsanti restano interi.
                Text(
                    state.current?.name.orEmpty(), color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp).widthIn(max = 180.dp).weight(1f, fill = false),
                )
                EmuChip("❒ Finestra") { state.fullscreen = false }
                screenChips(true)
                EmuChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
                EmuChip(state.guests.chipLabel()) { state.guests.toggle() }
                EmuChip("✕ Chiudi") { state.closeGame() }
            }
        }
    }
}

/**
 * Vista della TV. A schermo intero una SurfaceView (livello a parte, consuma meno, come Sunflower);
 * in finestra una TextureView, che segue angoli, trasparenze e animazioni della finestra.
 */
@Composable
private fun EmuSurface(surfaceView: Boolean, state: EmuState<*>) {
    AndroidView(
        factory = { ctx ->
            if (surfaceView) {
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) {
                            val f = h.surfaceFrame
                            state.surfaceReady(h.surface, f.width(), f.height(), h)
                        }

                        override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) =
                            state.surfaceResized(width, height, h)

                        override fun surfaceDestroyed(h: SurfaceHolder) = state.surfaceGone(h)
                    })
                }
            } else {
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) =
                            state.surfaceReady(Surface(st), width, height, st)

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) =
                            state.surfaceResized(width, height, st)

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            state.surfaceGone(st)
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * Tasto-icona nelle bande ai lati dei comandi sul telefono: largo al massimo quanto la banda (che col
 * foro della fotocamera da un lato è stretta), [label] per TalkBack. [active] = acceso, [danger] = rosso
 * (conferma della chiusura).
 */
@Composable
fun EmuSideIcon(symbol: String, label: String, active: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.widthIn(max = 56.dp).fillMaxWidth().heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    danger -> Color(0xFF8C2A22)
                    active -> Color(0xFF2E4A78)
                    else -> Color(0xFF1C1E24)
                },
            )
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = Color(0xFFE2E5EA), fontSize = 22.sp)
    }
}

// ---------------------------------------------------------------- Notifica di pausa

/**
 * Notifica "partita in pausa" quando la TV non si vede più (hub staccato, finestra ridotta a icona):
 * l'emulatore resta fermo in memoria finché il monitor non torna, e da qui lo si chiude senza
 * ricollegare niente. La mostra l'app e non il plugin, che il permesso delle notifiche non ce l'ha.
 * Una per emulatore ([channel], [id], [action] diversi); il tasto arriva a [EmuNotificationReceiver].
 */
class EmuPauseNotice(
    private val channel: String,
    private val id: Int,
    internal val action: String,
    private val appName: String,
    private val icon: Int,
) {
    /** Partita a cui si riferisce la notifica (il tasto "Chiudi gioco" chiude questa). */
    @Volatile
    internal var state: EmuState<*>? = null

    fun show(context: Context, s: EmuState<*>, game: String?) {
        val app = context.applicationContext
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            android.app.NotificationChannel(channel, "$appName in pausa", android.app.NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Gioco fermo perché il monitor si è scollegato: tasto per chiuderlo"
                setSound(null, null)
            },
        )
        state = s
        val close = android.app.PendingIntent.getBroadcast(
            app, id, Intent(app, EmuNotificationReceiver::class.java).setAction(action),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            android.app.PendingIntent.getActivity(app, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        val text = "Ricollega il monitor (o apri il desktop sul telefono) per continuare da dove eri. " +
            "Chiudendo, i progressi non salvati nel gioco si perdono."
        val n = android.app.Notification.Builder(app, channel)
            .setSmallIcon(icon)
            .setContentTitle(game?.let { "$it in pausa" } ?: "$appName in pausa")
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { open?.let { setContentIntent(it) } }
            .addAction(android.app.Notification.Action.Builder(null, "Chiudi gioco", close).build())
            .build()
        runCatching { nm.notify(id, n) }
    }

    fun hide(context: Context, s: EmuState<*>) {
        if (state !== s) return
        state = null
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(id) }
    }

    internal fun onClose(context: Context) {
        val s = state
        state = null
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(id) }
        s?.closeGame()
    }

    companion object {
        /** Notifiche di tutti gli emulatori, per il ricevitore (che arriva dall'azione). */
        internal val all = java.util.concurrent.CopyOnWriteArrayList<EmuPauseNotice>()

        fun register(n: EmuPauseNotice): EmuPauseNotice = n.also { all.add(it) }
    }
}

/** Tasto "Chiudi gioco" della notifica di un emulatore in pausa. */
class EmuNotificationReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EmuPauseNotice.all.firstOrNull { it.action == intent.action }?.onClose(context)
    }
}
