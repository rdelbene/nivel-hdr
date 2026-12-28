package com.rdelbene.nivelhdr

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cartel: después de cada foto muestra encima de la cámara si salió bien, quemada, movida o muy oscura.
 * Usa una copia en memoria de la foto: no escribe nada y, si algo falla, el ajuste del Ultra HDR sigue igual.
 */
object Cartel {
    enum class Tipo(val color: Int, val texto: Int, val clave: String) {
        BIEN(Color.rgb(30, 125, 60), Color.WHITE, "avBien"),
        QUEMADA(Color.rgb(190, 40, 35), Color.WHITE, "avQuemada"),
        MOVIDA(Color.rgb(240, 190, 40), Color.BLACK, "avMovida"),
        OSCURA(Color.rgb(35, 70, 150), Color.WHITE, "avOscura")
    }

    /** Desde qué porcentaje de la foto se avisa. */
    val PASOS_QUEMADA = listOf(0.5f, 1f, 1.5f, 2f, 3f, 4f, 5f, 7f, 10f, 15f)
    val PASOS_OSCURA = listOf(10f, 15f, 20f, 25f, 30f, 40f, 50f, 60f)
    /** Nitidez mínima para "movida": solo si es mucho, si se nota, apenas. */
    val LIMITE_MOVIDA = listOf(0.285f, 0.305f, 0.32f)

    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var actual: View? = null
    private var gestor: WindowManager? = null
    private val sacar = Runnable { quitar() }

    // ------------------------------------------------------------------ ajustes (aparte de "cfg")

    private fun p(ctx: Context) = ctx.getSharedPreferences("cartel", Context.MODE_PRIVATE)
    fun isOn(ctx: Context) = p(ctx).getBoolean("on", false)
    fun setOn(ctx: Context, on: Boolean) { setSi(ctx, "on", on); if (!on) main.post(sacar) }
    fun canShow(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun avisa(ctx: Context, t: Tipo) = p(ctx).getBoolean(t.clave, true)
    fun vibra(ctx: Context) = p(ctx).getBoolean("vibrar", true)
    fun abreFoto(ctx: Context) = p(ctx).getBoolean("abrir", true)
    fun setSi(ctx: Context, clave: String, v: Boolean) = p(ctx).edit().putBoolean(clave, v).apply()

    /** Límite de quemada. Si no se eligió, sale de la opción de la versión anterior (Poca, Normal, Mucha). */
    fun limQuemada(ctx: Context) = p(ctx).getFloat("limQuemada",
        listOf(5f, 2f, 1f)[p(ctx).getInt("quemada", 1).coerceIn(0, 2)])
    fun limOscura(ctx: Context) = p(ctx).getFloat("limOscura", 30f)
    fun setNum(ctx: Context, clave: String, v: Float) = p(ctx).edit().putFloat(clave, v).apply()

    /** 0 = solo si está muy movida, 1 = cuando se nota, 2 = apenas. */
    fun movida(ctx: Context) = p(ctx).getInt("movida", 1).coerceIn(0, 2)
    /** 0 = arriba, 1 = al medio, 2 = abajo. */
    fun lugar(ctx: Context) = p(ctx).getInt("lugar", 0).coerceIn(0, 2)
    fun setOpcion(ctx: Context, clave: String, v: Int) = p(ctx).edit().putInt(clave, v).apply()

    fun segBien(ctx: Context) = p(ctx).getFloat("segBien", 2.5f).coerceIn(1f, 10f)
    fun segAviso(ctx: Context) = p(ctx).getFloat("segAviso", 5f).coerceIn(1f, 10f)
    fun segundos(ctx: Context, t: Tipo) = if (t == Tipo.BIEN) segBien(ctx) else segAviso(ctx)

    fun exportar(ctx: Context) = JSONObject().apply {
        put("on", isOn(ctx)); put("vibrar", vibra(ctx)); put("abrir", abreFoto(ctx))
        for (t in Tipo.values()) put(t.clave, avisa(ctx, t))
        put("limQuemada", limQuemada(ctx).toDouble()); put("limOscura", limOscura(ctx).toDouble())
        put("segBien", segBien(ctx).toDouble()); put("segAviso", segAviso(ctx).toDouble())
        put("movida", movida(ctx)); put("lugar", lugar(ctx))
    }

    fun importar(ctx: Context, o: JSONObject) {
        val e = p(ctx).edit()
        for (k in listOf("on", "vibrar", "abrir") + Tipo.values().map { it.clave }) if (o.has(k)) e.putBoolean(k, o.getBoolean(k))
        for (k in listOf("limQuemada", "limOscura", "segBien", "segAviso")) if (o.has(k)) e.putFloat(k, o.getDouble(k).toFloat())
        for (k in listOf("movida", "lugar")) if (o.has(k)) e.putInt(k, o.getInt(k))
        e.apply()
    }

    // ------------------------------------------------------------------ foto nueva

    /** Qué le pasa a una foto, sin mirar qué avisos están prendidos. */
    fun quemada(ctx: Context, pct: Float) = pct >= limQuemada(ctx)
    fun oscura(ctx: Context, pct: Float) = pct >= limOscura(ctx)
    fun movida(ctx: Context, nitidez: Float, opcion: Int = movida(ctx)) = nitidez >= 0 && nitidez < LIMITE_MOVIDA[opcion]

    /** El aviso para una foto: el tipo manda el color; si hay más de un problema, el texto los junta. */
    fun veredicto(ctx: Context, quemado: Float, negro: Float, nitidez: Float): Pair<Tipo, String> {
        val hay = mutableListOf<Pair<Tipo, String>>()
        if (avisa(ctx, Tipo.MOVIDA) && movida(ctx, nitidez)) hay += Tipo.MOVIDA to "Movida"
        if (avisa(ctx, Tipo.QUEMADA) && quemada(ctx, quemado)) hay += Tipo.QUEMADA to "Quemada " + pct(quemado)
        if (avisa(ctx, Tipo.OSCURA) && oscura(ctx, negro)) hay += Tipo.OSCURA to "Muy oscura"
        if (hay.isEmpty()) return Tipo.BIEN to "Bien"
        return hay[0].first to hay.joinToString(" · ") { it.second }
    }

    fun pct(v: Float) = if (v < 10f && v % 1f != 0f) "%.1f %%".format(v) else "%.0f %%".format(v)

    /** Fotos ya medidas en este proceso: id -> tamaño del archivo que se midió. */
    private val medidas = HashMap<Long, Int>() // solo se toca en el hilo de [exec]
    private val enCola = AtomicBoolean(false)

    /**
     * Camino rápido: la llama el servicio con cada aviso de la galería, sin esperar al ajuste del Ultra HDR.
     * Mide la foto apenas la cámara la termina de guardar.
     */
    fun revisar(ctx: Context) {
        if (!isOn(ctx) || !enCola.compareAndSet(false, true)) return
        exec.execute {
            enCola.set(false)
            try {
                val yaVistas = registro(ctx).map { it.id }.toSet()
                val nuevas = mutableListOf<Triple<Long, String, Long>>()
                ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.OWNER_PACKAGE_NAME, MediaStore.Images.Media.IS_PENDING),
                    "${MediaStore.Images.Media.DATE_ADDED} >= ? AND ${MediaStore.Images.Media.MIME_TYPE} = ? AND ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf((System.currentTimeMillis() / 1000 - 30).toString(), "image/jpeg", "DCIM/%"), "${MediaStore.Images.Media._ID} ASC")?.use { q ->
                    while (q.moveToNext()) {
                        val id = q.getLong(0)
                        if (q.getInt(4) != 0 || q.getString(3) == ctx.packageName || id in medidas || id in yaVistas) continue
                        nuevas += Triple(id, q.getString(1) ?: continue, q.getLong(2))
                    }
                }
                for ((id, ruta, _) in nuevas) {
                    // si la cámara todavía está escribiendo, no se puede abrir: se reintenta enseguida
                    for (k in 0 until 12) {
                        val f = File(ruta)
                        val ok = try { medirYMostrar(ctx, id, f.name, f.readBytes(), f.lastModified()); true } catch (_: Throwable) { false }
                        if (ok) break
                        Thread.sleep(120)
                    }
                    // si no se pudo, queda el camino de abajo, que corre con el ajuste
                }
            } catch (_: Throwable) {}
        }
    }

    /**
     * Respaldo: la llama el automático justo antes de ajustar. Si la foto ya se midió y el archivo es el mismo, no hace
     * nada; si la cámara lo reemplazó por una versión más procesada, mide de nuevo.
     */
    fun fotoNueva(ctx: Context, id: Long, nombre: String, bytes: ByteArray, guardada: Long) {
        exec.execute {
            if (medidas[id] == bytes.size) return@execute
            try { medirYMostrar(ctx, id, nombre, bytes, guardada) }
            catch (e: Throwable) {
                main.post { anotar(ctx, Registro(id, nombre, System.currentTimeMillis(), "No se pudo medir", 0f, 0f, -1f, 0f, e.javaClass.simpleName)) }
            }
        }
    }

    private fun medirYMostrar(ctx: Context, id: Long, nombre: String, bytes: ByteArray, guardada: Long) {
        val bmp = decodificar(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), 1024)
        val m = medir(bmp, recorte(ByteArrayInputStream(bytes)))
        bmp.recycle()
        medidas[id] = bytes.size
        val (tipo, texto) = veredicto(ctx, m.quemado, m.negro, m.nitidez)
        main.post {
            val seg = (System.currentTimeMillis() - guardada).coerceAtLeast(0) / 1000.0
            val se = avisa(ctx, tipo)
            val nota = texto + (if (se) "" else " (sin cartel)")
            val antes = registro(ctx).firstOrNull { it.id == id }
            // segunda medida de la misma foto: solo se vuelve a mostrar si cambió el resultado
            val repetido = antes != null && antes.texto == nota
            val error = if (se && !repetido) mostrar(ctx, tipo, texto, id) else antes?.error
            if (se && !repetido) vibrar(ctx, tipo)
            anotar(ctx, Registro(id, nombre, antes?.cuando ?: System.currentTimeMillis(), nota,
                m.quemado, m.negro, m.nitidez, antes?.seg ?: seg.toFloat(), error))
        }
    }

    fun decodificar(src: ImageDecoder.Source, lado: Int): Bitmap = ImageDecoder.decodeBitmap(src) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val s = lado.toFloat() / maxOf(info.size.width, info.size.height)
        if (s < 1f) d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
    }

    private fun pixeles(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    /**
     * Mide la foto ya achicada a 1024 px. Con mucho zoom digital la imagen es blanda aunque esté quieta: desde 3x de
     * recorte, la nitidez se mide más chica, en proporción.
     */
    fun medir(bmp: Bitmap, recorte: Double): Medida {
        val m = Medida.de(pixeles(bmp), bmp.width, bmp.height)
        if (recorte <= 3.0) return m
        val f = maxOf(3.0 / recorte, 0.35)
        val ch = Bitmap.createScaledBitmap(bmp, (bmp.width * f).toInt().coerceAtLeast(1), (bmp.height * f).toInt().coerceAtLeast(1), true)
        val n = Medida.nitidez(Medida.gris(pixeles(ch)), ch.width, ch.height)
        if (ch !== bmp) ch.recycle()
        return m.conNitidez(n)
    }

    /** Recorte del zoom digital según los datos de la foto (1 = sin zoom o sin datos). */
    fun recorte(s: InputStream): Double = try { HdrEngine.zoomOf(ExifInterface(s))?.crop ?: 1.0 } catch (_: Exception) { 1.0 }

    // ------------------------------------------------------------------ registro de las últimas fotos

    class Registro(val id: Long, val nombre: String, val cuando: Long, val texto: String,
                   val quemado: Float, val negro: Float, val nitidez: Float, val seg: Float, val error: String?) {
        val medida get() = texto != "No se pudo medir"
    }

    /** Cambia cuando cambia la forma de medir la nitidez: los valores viejos no se pueden comparar. */
    private const val ESCALA = 3

    private fun log(ctx: Context) = ctx.getSharedPreferences("cartel_log", Context.MODE_PRIVATE)

    fun registro(ctx: Context): List<Registro> = try {
        val a = JSONArray(log(ctx).getString("fotos", "[]"))
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Registro(o.getLong("id"), o.getString("n"), o.getLong("t"), o.getString("x"), o.getDouble("q").toFloat(),
                o.getDouble("o").toFloat(), if (o.optInt("m") == ESCALA) o.getDouble("s").toFloat() else -1f, o.getDouble("d").toFloat(), if (o.has("e")) o.getString("e") else null)
        }
    } catch (_: Exception) { emptyList() }

    /**
     * Estado de las fotos del registro según la galería: las que están y cuáles están en la papelera. Las que no
     * aparecen en ninguno se borraron. Null si no se pudo consultar.
     */
    fun estado(ctx: Context, fotos: List<Registro>): Pair<Set<Long>, Set<Long>>? {
        if (fotos.isEmpty()) return emptySet<Long>() to emptySet()
        return try {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns._ID} IN (${fotos.joinToString(",") { it.id.toString() }})")
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            val estan = HashSet<Long>(); val papelera = HashSet<Long>()
            ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED), args, null)?.use { q ->
                while (q.moveToNext()) (if (q.getInt(1) != 0) papelera else estan).add(q.getLong(0))
                estan to papelera
            }
        } catch (_: Exception) { null }
    }

    private fun anotar(ctx: Context, r: Registro) {
        val a = JSONArray()
        for (x in (listOf(r) + registro(ctx).filter { it.id != r.id }).take(40)) a.put(JSONObject().apply {
            put("id", x.id); put("n", x.nombre); put("t", x.cuando); put("x", x.texto)
            put("q", x.quemado.toDouble()); put("o", x.negro.toDouble()); put("s", x.nitidez.toDouble()); put("d", x.seg.toDouble()); put("m", ESCALA)
            if (x.error != null) put("e", x.error)
        })
        log(ctx).edit().putString("fotos", a.toString()).apply()
    }

    fun borrarRegistro(ctx: Context) = log(ctx).edit().clear().apply()

    // ------------------------------------------------------------------ mostrar

    /** Un toque si está quemada, dos si está movida, uno largo si está muy oscura. Nunca si está bien. */
    fun vibrar(ctx: Context, tipo: Tipo) {
        if (!vibra(ctx)) return
        val ef = when (tipo) {
            Tipo.BIEN -> return
            Tipo.QUEMADA -> VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE)
            Tipo.MOVIDA -> VibrationEffect.createWaveform(longArrayOf(0, 70, 130, 70), -1)
            Tipo.OSCURA -> VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        try {
            // como notificación: Android ignora las vibraciones comunes de una app que no está en pantalla
            ctx.getSystemService(VibratorManager::class.java).defaultVibrator
                .vibrate(ef, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } catch (_: Exception) {}
    }

    /** Muestra el cartel (en el hilo principal). [id]: foto que se abre al tocarlo. Devuelve el error, o null. */
    fun mostrar(ctx: Context, tipo: Tipo, texto: String, id: Long? = null): String? {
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
                setTextColor(tipo.texto)
                setPadding((22 * d).toInt(), (11 * d).toInt(), (22 * d).toInt(), (11 * d).toInt())
                background = GradientDrawable().apply { cornerRadius = 28 * d; setColor(tipo.color) }
                setOnClickListener {
                    if (id != null && abreFoto(app)) try {
                        app.startActivity(Intent(app, VerFotoActivity::class.java).putExtra("id", id)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                    main.removeCallbacks(sacar)
                    main.postDelayed(sacar, 300) // Android deja abrir la foto porque el cartel está a la vista
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply {
                title = "Cartel Nivel HDR"
                when (lugar(app)) {
                    0 -> { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (130 * d).toInt() }
                    1 -> gravity = Gravity.CENTER
                    else -> { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = (250 * d).toInt() } // arriba del disparador
                }
            }
            val wm = app.getSystemService(WindowManager::class.java)
            wm.addView(v, lp)
            actual = v; gestor = wm
            main.postDelayed(sacar, (segundos(app, tipo) * 1000).toLong())
            null
        } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
    }

    private fun quitar() {
        val v = actual ?: return
        actual = null
        try { gestor?.removeView(v) } catch (_: Exception) {}
    }
}
