package com.rdelbene.nivelhdr

import android.content.Context
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Cartel (prueba): después de cada foto muestra encima de la cámara si salió bien, quemada o movida.
 * Usa una copia en memoria de la foto: no escribe nada y, si algo falla, el ajuste del Ultra HDR sigue igual.
 */
object Cartel {
    enum class Tipo(val color: Int) {
        BIEN(Color.rgb(30, 125, 60)), QUEMADA(Color.rgb(190, 40, 35)), MOVIDA(Color.rgb(240, 190, 40))
    }

    /** Sensibilidad: nombre y límite. */
    val QUEMADA = listOf("Poca (desde 5 %)" to 5f, "Normal (desde 2 %)" to 2f, "Mucha (desde 1 %)" to 1f)
    val MOVIDA = listOf("Poca" to 0.285f, "Normal" to 0.30f, "Mucha" to 0.33f)

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var actual: View? = null
    private var gestor: WindowManager? = null
    private val sacar = Runnable { quitar() }

    // preferencias aparte de "cfg": no se mezclan con los ajustes de la app
    private fun p(ctx: Context) = ctx.getSharedPreferences("cartel", Context.MODE_PRIVATE)
    fun isOn(ctx: Context) = p(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) { p(ctx).edit().putBoolean("on", on).apply(); if (!on) main.post(sacar) }
    fun canShow(ctx: Context) = Settings.canDrawOverlays(ctx)
    fun nivel(ctx: Context, clave: String) = p(ctx).getInt(clave, 1).coerceIn(0, 2)
    fun setNivel(ctx: Context, clave: String, v: Int) = p(ctx).edit().putInt(clave, v).apply()
    fun registro(ctx: Context): String = p(ctx).getString("registro", "") ?: ""
    fun borrarRegistro(ctx: Context) = p(ctx).edit().remove("registro").apply()

    /** La llama el automático con los bytes de la foto recién guardada. Vuelve enseguida: mide en otro hilo. */
    fun fotoNueva(ctx: Context, nombre: String, bytes: ByteArray, guardada: Long) {
        exec.execute {
            try {
                val m = medir(bytes)
                val quemada = m.esQuemada(QUEMADA[nivel(ctx, "quemada")].second)
                val movida = m.esMovida(MOVIDA[nivel(ctx, "movida")].second)
                val pct = "%.0f %%".format(m.quemado)
                val (tipo, texto) = when {
                    movida && quemada -> Tipo.MOVIDA to "Movida · quemada $pct"
                    movida -> Tipo.MOVIDA to "Movida"
                    quemada -> Tipo.QUEMADA to "Quemada $pct"
                    else -> Tipo.BIEN to "Bien"
                }
                val seg = (System.currentTimeMillis() - guardada).coerceAtLeast(0) / 1000.0
                val nit = if (m.nitidez < 0) "sin detalle" else "%.2f".format(m.nitidez)
                val detalle = "quemado %.1f %% · nitidez %s · a los %.1f s".format(m.quemado, nit, seg)
                main.post { anotar(ctx, nombre, texto, detalle, mostrar(ctx, tipo, texto)) }
            } catch (e: Throwable) {
                anotar(ctx, nombre, "no se pudo medir", e.javaClass.simpleName, null)
            }
        }
    }

    private fun medir(bytes: ByteArray): Medida {
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = 1024f / maxOf(info.size.width, info.size.height)
            if (s < 1f) d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
        }
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return Medida.de(px, w, h)
    }

    @Synchronized
    private fun anotar(ctx: Context, nombre: String, texto: String, detalle: String, error: String?) {
        val hora = SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(Date())
        val linea = "$hora  $texto\n$nombre\n$detalle" + (if (error != null) "\nNo se pudo mostrar: $error" else "")
        val lista = (listOf(linea) + registro(ctx).split("\n\n").filter { it.isNotBlank() }).take(40)
        p(ctx).edit().putString("registro", lista.joinToString("\n\n")).apply()
    }

    /** Muestra el cartel (en el hilo principal). Devuelve el error, o null si Android lo aceptó. */
    fun mostrar(ctx: Context, tipo: Tipo, texto: String): String? {
        if (!canShow(ctx)) return "falta el permiso \"Mostrar sobre otras apps\""
        main.removeCallbacks(sacar)
        quitar()
        return try {
            val app = ctx.applicationContext
            val d = app.resources.displayMetrics.density
            val v = TextView(app).apply {
                text = texto
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (tipo == Tipo.MOVIDA) Color.BLACK else Color.WHITE)
                setPadding((22 * d).toInt(), (11 * d).toInt(), (22 * d).toInt(), (11 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 28 * d; setColor(tipo.color) }
                setOnClickListener { main.removeCallbacks(sacar); quitar() }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (130 * d).toInt(); title = "Cartel Nivel HDR" }
            val wm = app.getSystemService(WindowManager::class.java)
            wm.addView(v, lp)
            actual = v; gestor = wm
            main.postDelayed(sacar, if (tipo == Tipo.BIEN) 2500L else 5000L)
            null
        } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
    }

    private fun quitar() {
        val v = actual ?: return
        actual = null
        try { gestor?.removeView(v) } catch (_: Exception) {}
    }
}
