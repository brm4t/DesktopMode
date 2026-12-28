package it.brm4t.desktopmode.presentation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import it.brm4t.desktopmode.remote.api.IRemoteStream
import it.brm4t.desktopmode.remote.api.IRemoteStreamCallback
import it.brm4t.desktopmode.remote.api.RemoteStreamApi

private const val TAG = "FDC-Remote"

/**
 * Plugin di streaming (APK separato, es. "Desktop – Moonlight", licenza GPL a parte): qui solo la
 * ricerca del plugin. Il contratto è in :remote-api (IRemoteStream), lo stato in [RemoteStreamState].
 */
object RemoteStream {
    private fun bindIntent() = Intent(RemoteStreamApi.ACTION_BIND).setPackage(RemoteStreamApi.PLUGIN_PACKAGE)

    /** Il plugin è installato (e il suo servizio è raggiungibile: serve `<queries>` nel manifest)? */
    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.queryIntentServices(bindIntent(), 0).isNotEmpty() }.getOrDefault(false)

    internal fun intent(): Intent = bindIntent()
}

/**
 * Finestra "Gioco dal PC": si collega al servizio del plugin e gli passa la Surface della TextureView.
 * Il plugin ci disegna dentro direttamente (decodifica video nel suo processo, niente copie).
 * Tutto sul thread principale tranne le notizie del plugin, che arrivano su un thread binder.
 */
class RemoteStreamState(context: Context) {
    private val appContext = context.applicationContext
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Stato per l'interfaccia (RemoteStreamApi.STATE_*) e messaggio del plugin. */
    var state by mutableIntStateOf(RemoteStreamApi.STATE_IDLE)
        private set
    var message by mutableStateOf("Collegamento al plugin…")
        private set

    /**
     * Dove sta l'immagine del PC (pixel della plancia): sopra di lei il nostro cursore si nasconde,
     * perché il PC disegna già il suo dentro il video.
     */
    var imageBounds: androidx.compose.ui.geometry.Rect? = null

    private var service: IRemoteStream? = null
    private var bound = false
    private var surface: Surface? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var started = false

    private val callback = object : IRemoteStreamCallback.Stub() {
        override fun onState(state: Int, message: String?) {
            main.post {
                this@RemoteStreamState.state = state
                this@RemoteStreamState.message = message.orEmpty()
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = IRemoteStream.Stub.asInterface(binder)
            val version = runCatching { s.apiVersion() }.getOrDefault(-1)
            Log.i(TAG, "Plugin collegato, versione $version")
            if (version != RemoteStreamApi.VERSION) {
                fail("Plugin di una versione diversa ($version): aggiorna app e plugin insieme")
                return
            }
            service = s
            message = "Plugin collegato"
            startIfReady()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Il processo del plugin è morto (chiuso dal sistema o crashato): Android lo riavvia da solo
            // finché siamo collegati, e onServiceConnected ricomincia.
            Log.w(TAG, "Plugin disconnesso")
            service = null
            started = false
            state = RemoteStreamApi.STATE_ERROR
            message = "Il plugin si è chiuso: riavvio…"
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(TAG, "Collegamento al plugin perso")
            fail("Collegamento al plugin perso: chiudi e riapri la finestra")
        }

        override fun onNullBinding(name: ComponentName?) = fail("Il plugin non ha accettato il collegamento")
    }

    init {
        bound = runCatching {
            // BIND_IMPORTANT: il plugin ha la stessa priorità del desktop (in primo piano), così il
            // sistema non lo chiude mentre si gioca. BIND_INCLUDE_CAPABILITIES: può usare la rete
            // come un'app in primo piano.
            appContext.bindService(
                RemoteStream.intent(),
                connection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_INCLUDE_CAPABILITIES,
            )
        }.onFailure { Log.w(TAG, "bindService non riuscito", it) }.getOrDefault(false)
        Log.i(TAG, "bindService = $bound")
        if (!bound) fail("Plugin non trovato o bloccato dal sistema (su HyperOS: consenti l'avvio automatico del plugin)")
    }

    private fun fail(text: String) {
        state = RemoteStreamApi.STATE_ERROR
        message = text
    }

    private fun startIfReady() {
        val s = service ?: return
        val surf = surface ?: return
        runCatching {
            if (started) {
                s.surfaceChanged(surf, surfaceW, surfaceH)
            } else {
                s.start(Bundle(), surf, surfaceW, surfaceH, callback)
                started = true
            }
        }.onFailure {
            Log.w(TAG, "Chiamata al plugin non riuscita", it)
            fail("Il plugin non risponde")
        }
    }

    fun surfaceReady(s: Surface, width: Int, height: Int) {
        surface = s
        surfaceW = width
        surfaceH = height
        startIfReady()
    }

    fun surfaceResized(width: Int, height: Int) {
        surfaceW = width
        surfaceH = height
        if (started) startIfReady()
    }

    /** La TextureView se ne va (finestra ridotta, spostata su un altro schermo): il plugin smette di disegnare. */
    fun surfaceGone() {
        if (started) runCatching { service?.stop() }
        started = false
        surface?.release()
        surface = null
    }

    fun close() {
        surfaceGone()
        if (bound) runCatching { appContext.unbindService(connection) }
        bound = false
        service = null
    }

    // --- Input: chiamate oneway, non aspettano il plugin ---

    fun pointer(x: Float, y: Float) {
        if (started) runCatching { service?.pointerMove(x, y) }
    }

    fun button(button: Int, down: Boolean) {
        if (started) runCatching { service?.pointerButton(button, down) }
    }

    fun scroll(dx: Float, dy: Float) {
        if (started) runCatching { service?.scroll(dx, dy) }
    }

    /** Tasto della tastiera fisica: true = mandato al plugin. */
    fun key(event: android.view.KeyEvent): Boolean {
        if (!started) return false
        val down = when (event.action) {
            android.view.KeyEvent.ACTION_DOWN -> true
            android.view.KeyEvent.ACTION_UP -> false
            else -> return false
        }
        runCatching { service?.key(event.keyCode, event.metaState, down) }
        return true
    }
}

/** Finestra "Gioco dal PC": l'immagine del plugin, con sopra lo stato finché non arriva il video. */
@Composable
fun RemoteStreamApp(window: InternalWindow, controller: PresentationController) {
    val state = window.state as RemoteStreamState
    SideEffect { window.title = "Gioco dal PC" }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
      // Il PC manda 16:9: l'immagine sta in un riquadro 16:9 (bande nere ai lati), così non si
      // deforma e le coordinate del mouse corrispondono a quelle del PC.
      Box(
          Modifier
              .aspectRatio(16f / 9f)
              .onGloballyPositioned { state.imageBounds = it.boundsInRoot() },
      ) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            state.surfaceReady(Surface(st), width, height)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                            state.surfaceResized(width, height)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            state.surfaceGone()
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        // Mouse sopra l'immagine: posizione in 0..1 e tasti, al plugin. Sopra la TextureView perché
        // gli eventi del nostro cursore arrivano come tocchi e passaggi del mouse sulla plancia.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(state) {
                    var primary = false
                    var secondary = false
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull() ?: continue
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            state.pointer((c.position.x / w).coerceIn(0f, 1f), (c.position.y / h).coerceIn(0f, 1f))
                            when (e.type) {
                                PointerEventType.Scroll -> state.scroll(-c.scrollDelta.x, -c.scrollDelta.y)
                                PointerEventType.Press, PointerEventType.Release, PointerEventType.Move -> {
                                    // I nostri clic arrivano come tocchi (niente tasti del mouse): tocco = sinistro.
                                    val p = if (e.buttons.isPrimaryPressed || e.buttons.isSecondaryPressed) {
                                        e.buttons.isPrimaryPressed
                                    } else {
                                        c.pressed
                                    }
                                    val s = e.buttons.isSecondaryPressed
                                    if (p != primary) state.button(RemoteStreamApi.BUTTON_LEFT, p)
                                    if (s != secondary) state.button(RemoteStreamApi.BUTTON_RIGHT, s)
                                    primary = p
                                    secondary = s
                                }
                                else -> Unit
                            }
                            e.changes.forEach { it.consume() }
                        }
                    }
                },
        )
      }
        if (state.state != RemoteStreamApi.STATE_STREAMING) {
            Text(
                state.message.ifBlank { "In attesa del plugin…" },
                color = Color(0xFFE6E8EC),
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC202228))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
}
