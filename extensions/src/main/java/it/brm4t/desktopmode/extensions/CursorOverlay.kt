package it.brm4t.desktopmode.extensions

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Cursore sopra TUTTE le finestre del monitor (finestra di accessibilità: le altre app non la
 * vedono come una sovrapposizione che blocca i tocchi). L'immagine la disegna l'app con stile,
 * colore e dimensione scelti nell'app Schermi; qui la si sposta soltanto. Solo dal thread principale.
 */
internal class CursorOverlay(private val service: AccessibilityService) {
    private var view: ImageCursorView? = null
    private var wm: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var displayId = -1
    private var hotX = 0
    private var hotY = 0
    private var lastX = 0f
    private var lastY = 0f

    fun show(display: Int, image: Bitmap?, hx: Int, hy: Int) {
        if (image == null) return hide()
        hotX = hx
        hotY = hy
        val existing = view
        if (existing != null && display == displayId) {
            // Stesso monitor: cambia solo l'immagine (stile o dimensione scelti nell'app).
            existing.setImage(image, hx, hy)
            val lp = params ?: return
            if (lp.width != image.width || lp.height != image.height) {
                lp.width = image.width
                lp.height = image.height
            }
            place(lp)
            return
        }
        hide()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val d = service.getSystemService(DisplayManager::class.java).getDisplay(display) ?: return
        try {
            val ctx: Context = service.createDisplayContext(d)
                .createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
            val w = ctx.getSystemService(WindowManager::class.java)
            val lp = WindowManager.LayoutParams(
                image.width, image.height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "FdcCursor"
            }
            val v = ImageCursorView(ctx).apply { setImage(image, hx, hy) }
            w.addView(v, lp)
            view = v
            wm = w
            params = lp
            displayId = display
            place(lp)
        } catch (e: Exception) {
            Log.w(TAG, "Cursore non mostrato sul display $display", e)
        }
    }

    fun move(x: Float, y: Float) {
        lastX = x
        lastY = y
        params?.let(::place)
    }

    private fun place(lp: WindowManager.LayoutParams) {
        val v = view ?: return
        lp.x = (lastX - hotX).toInt()
        lp.y = (lastY - hotY).toInt()
        runCatching { wm?.updateViewLayout(v, lp) }
    }

    fun pressed(on: Boolean) {
        view?.let {
            // Clic: la forma si stringe un po' attorno alla punta.
            it.pivotX = hotX.toFloat()
            it.pivotY = hotY.toFloat()
            it.scaleX = if (on) 0.85f else 1f
            it.scaleY = if (on) 0.85f else 1f
        }
    }

    fun hide() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null
        wm = null
        params = null
        displayId = -1
    }

    private class ImageCursorView(context: Context) : View(context) {
        private var image: Bitmap? = null
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

        fun setImage(b: Bitmap, hx: Int, hy: Int) {
            image = b
            pivotX = hx.toFloat()
            pivotY = hy.toFloat()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            image?.let { canvas.drawBitmap(it, 0f, 0f, paint) }
        }
    }

    private companion object {
        const val TAG = "FdcExtCursor"
    }
}
