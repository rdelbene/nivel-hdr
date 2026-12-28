package com.rdelbene.nivelhdr

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** La foto en grande, con las zonas quemadas (rojo) y negras (azul) rayadas, el histograma y el botón Descartar. */
class VerFotoActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val REQ_TRASH = 1
    private var uri: Uri? = null
    private lateinit var foto: FotoView
    private lateinit var info: TextView
    private lateinit var datos: TextView
    private lateinit var hist: HistView
    private lateinit var zonasBtn: TextView
    private var turno = 0
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        foto = FotoView(this)
        hist = HistView(this)
        info = TextView(this).apply { textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) }
        datos = TextView(this).apply { textSize = 13f; setTextColor(Color.LTGRAY); setPadding(0, dp(2), 0, dp(8)) }
        zonasBtn = boton("", Color.rgb(55, 55, 55)) { foto.verZonas = !foto.verZonas; textoZonas() }
        textoZonas()
        val pie = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(14)) }
        pie.addView(info); pie.addView(datos)
        pie.addView(hist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)))
        val fila = LinearLayout(this).apply { setPadding(0, dp(12), 0, 0) }
        fun poner(v: View) = fila.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        poner(boton("Descartar", Color.rgb(150, 35, 30)) { descartar() })
        poner(zonasBtn)
        poner(boton("Volver", Color.rgb(30, 110, 60)) { finishAndRemoveTask() })
        pie.addView(fila)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK); fitsSystemWindows = true
            addView(foto, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(pie)
        })
        cargar(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); cargar(intent) }

    private fun textoZonas() { zonasBtn.text = if (foto.verZonas) "Ocultar zonas" else "Marcar zonas" }

    private fun boton(t: String, color: Int, f: () -> Unit) = TextView(this).apply {
        text = t; gravity = Gravity.CENTER; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        setPadding(dp(4), dp(13), dp(4), dp(13))
        background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(color) }
        setOnClickListener { f() }
    }

    private fun cargar(i: Intent) {
        val id = i.getLongExtra("id", -1)
        val u = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        uri = u
        val mio = ++turno
        foto.poner(null, null); hist.valores = null; datos.text = ""
        info.text = "Abriendo…"
        Thread {
            var b: Bitmap? = null
            // el automático puede estar escribiendo la foto justo ahora: se prueba unas veces
            for (k in 0 until 4) {
                try { b = Cartel.decodificar(ImageDecoder.createSource(contentResolver, u), 3072); break }
                catch (_: Throwable) { try { Thread.sleep(500) } catch (_: InterruptedException) {} }
            }
            val bmp = b
            if (bmp == null) {
                main.post { if (mio == turno) info.text = "No se pudo abrir la foto. Puede que ya no esté." }
                return@Thread
            }
            try {
                // se mide a 1024 px, igual que el cartel
                val s = minOf(1f, 1024f / maxOf(bmp.width, bmp.height))
                val ch = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * s).toInt()), maxOf(1, (bmp.height * s).toInt()), true)
                val w = ch.width; val h = ch.height
                val px = IntArray(w * h)
                ch.getPixels(px, 0, w, 0, 0, w, h)
                val m = Cartel.medir(ch, contentResolver.openInputStream(u)?.use { Cartel.recorte(it) } ?: 1.0)
                val hi = IntArray(256)
                for (g in Medida.gris(px)) hi[g.coerceIn(0, 255)]++
                val z = Medida.zonas(px, w, h)
                val rojo = Color.argb(230, 255, 40, 40); val azul = Color.argb(230, 60, 130, 255)
                for (y in 0 until h) for (x in 0 until w) {
                    val k = y * w + x
                    px[k] = if ((x + y) % 10 >= 5) 0 else when (z[k].toInt()) { 1 -> rojo; 2 -> azul; else -> 0 }
                }
                val capa = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
                val linea = toma(u)
                val v = Cartel.veredicto(this, m.quemado, m.negro, m.nitidez).second
                main.post {
                    if (mio != turno) return@post
                    foto.poner(bmp, capa); hist.valores = hi
                    info.text = v
                    datos.text = "Rojo, blanco total: ${Cartel.pct(m.quemado)}  ·  Azul, negro total: ${Cartel.pct(m.negro)}" + (if (linea.isEmpty()) "" else "\n$linea")
                }
            } catch (e: Throwable) {
                main.post { if (mio == turno) { foto.poner(bmp, null); info.text = "No se pudo medir la foto" } }
            }
        }.start()
    }

    /** "3x · ISO 200 · 1/250 s" según los datos que guarda la cámara. */
    private fun toma(u: Uri): String = try {
        contentResolver.openInputStream(u)?.use { s ->
            val ex = ExifInterface(s)
            val l = mutableListOf<String>()
            if (HdrEngine.lensOf(ex) == HdrEngine.Lens.FRONT) l += "Frontal"
            else HdrEngine.zoomOf(ex)?.let { l += (if (it.total % 1.0 < 0.05) "%.0fx" else "%.1fx").format(it.total) }
            ex.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS)?.let { l += "ISO $it" }
            val t = ex.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            if (t > 0) l += if (t < 0.5) "1/${(1 / t).roundToInt()} s" else "%.1f s".format(t)
            l.joinToString(" · ")
        } ?: ""
    } catch (_: Exception) { "" }

    private fun descartar() {
        val u = uri ?: return
        try {
            val pi = MediaStore.createTrashRequest(contentResolver, listOf(u), true)
            @Suppress("DEPRECATION")
            startIntentSenderForResult(pi.intentSender, REQ_TRASH, null, 0, 0, 0)
        } catch (e: Exception) { Toast.makeText(this, "No se pudo descartar: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_TRASH && resultCode == RESULT_OK) {
            Toast.makeText(this, "Está en la papelera por 30 días", Toast.LENGTH_SHORT).show()
            finishAndRemoveTask()
        }
    }

    /** Foto con zoom (dos dedos o doble toque) y la capa de zonas encima. */
    private class FotoView(ctx: Context) : View(ctx) {
        private var bmp: Bitmap? = null
        private var capa: Bitmap? = null
        private val mat = Matrix()
        private val pin = Paint(Paint.FILTER_BITMAP_FLAG)
        private val rect = RectF()
        private var base = 1f
        private var zoom = 1f
        var verZonas = true; set(v) { field = v; invalidate() }

        fun poner(b: Bitmap?, c: Bitmap?) { bmp = b; capa = c; encajar() }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = encajar()

        private fun encajar() {
            val b = bmp
            zoom = 1f; mat.reset()
            if (b != null && width > 0 && height > 0) {
                base = minOf(width.toFloat() / b.width, height.toFloat() / b.height)
                mat.postScale(base, base)
                acomodar()
            }
            invalidate()
        }

        /** Centra la foto si sobra lugar, y no deja correrla más allá del borde. */
        private fun acomodar() {
            val b = bmp ?: return
            rect.set(0f, 0f, b.width.toFloat(), b.height.toFloat()); mat.mapRect(rect)
            fun corr(a: Float, z: Float, lado: Float) = when {
                z - a <= lado -> (lado - (z - a)) / 2 - a
                a > 0 -> -a
                z < lado -> lado - z
                else -> 0f
            }
            mat.postTranslate(corr(rect.left, rect.right, width.toFloat()), corr(rect.top, rect.bottom, height.toFloat()))
        }

        private fun escalar(f: Float, x: Float, y: Float) {
            val n = (zoom * f).coerceIn(1f, 12f)
            mat.postScale(n / zoom, n / zoom, x, y); zoom = n
            acomodar(); invalidate()
        }

        private val pellizco = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean { escalar(d.scaleFactor, d.focusX, d.focusY); return true }
        })
        private val gestos = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                mat.postTranslate(-dx, -dy); acomodar(); invalidate(); return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean { escalar(if (zoom > 1.1f) 1f / zoom else 4f, e.x, e.y); return true }
        })

        override fun onTouchEvent(e: MotionEvent): Boolean {
            pellizco.onTouchEvent(e)
            if (!pellizco.isInProgress) gestos.onTouchEvent(e)
            return true
        }

        override fun onDraw(c: Canvas) {
            val b = bmp ?: return
            c.save(); c.concat(mat)
            c.drawBitmap(b, 0f, 0f, pin)
            val z = capa
            if (verZonas && z != null) { rect.set(0f, 0f, b.width.toFloat(), b.height.toFloat()); c.drawBitmap(z, null, rect, pin) }
            c.restore()
        }
    }

    /** Histograma del brillo: de negro (izquierda) a blanco (derecha), con los extremos en azul y rojo. */
    private class HistView(ctx: Context) : View(ctx) {
        var valores: IntArray? = null; set(v) { field = v; invalidate() }
        private val pin = Paint()
        override fun onDraw(c: Canvas) {
            pin.color = Color.rgb(28, 28, 28)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), pin)
            val v = valores ?: return
            // los extremos pueden ser enormes: la escala sale del resto, así no aplastan el dibujo
            val max = (4..251).maxOf { v[it] }.coerceAtLeast(1)
            val paso = width / 256f
            for (i in 0..255) {
                pin.color = when { i >= 250 -> Color.rgb(255, 70, 70); i <= 6 -> Color.rgb(80, 145, 255); else -> Color.rgb(205, 205, 205) }
                val alto = height * minOf(1f, v[i].toFloat() / max)
                c.drawRect(i * paso, height - alto, (i + 1) * paso, height.toFloat(), pin)
            }
        }
    }
}
