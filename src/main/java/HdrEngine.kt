package com.rdelbene.nivelhdr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.ln
import kotlin.math.pow

/*
 * Motor común del automático y del modo manual: decide el nivel de cada foto (lente, escena) y arma el archivo
 * (ajusta el gain map que ya trae, lo rehace con otro estilo, o se lo agrega a las que no tienen).
 */
object HdrEngine {
    const val STOCK_BOOST = 4.93
    val STOCK_STOPS = ln(STOCK_BOOST) / ln(2.0)
    private const val PREFS = "cfg"

    enum class Lens(val label: String, val key: String, val defPct: Int) {
        MAIN("1x", "pctMain", 100), UW("0.5x", "pctUw", 100), TELE("3x", "pctTele", 100), FRONT("frontal", "pctFront", 60)
    }

    // ------------------------------------------------------------------ ajustes

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun baseLevel(ctx: Context) = p(ctx).getFloat("tuneBoost", 2.5f).toDouble()
    fun setBaseLevel(ctx: Context, v: Double) = p(ctx).edit().putFloat("tuneBoost", v.toFloat()).apply()
    fun perLens(ctx: Context) = p(ctx).getBoolean("perLens", false)
    fun setPerLens(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("perLens", on).apply()
    fun lensPct(ctx: Context, l: Lens) = p(ctx).getInt(l.key, l.defPct)
    fun setLensPct(ctx: Context, l: Lens, v: Int) = p(ctx).edit().putInt(l.key, v).apply()
    /**
     * Ultra HDR prendido o apagado en cada lente (automático). Apagado: la x1 queda en ×1 (sin luz extra,
     * se puede volver a subir) y a x0.5, x3 y frontal no se les agrega. Por defecto x0.5/x3/frontal siguen
     * al ajuste viejo "Agregar Ultra HDR a x0.5, x3 y frontal".
     */
    fun lensOn(ctx: Context, l: Lens) = p(ctx).getBoolean("on_" + l.key, if (l == Lens.MAIN) true else p(ctx).getBoolean("autoAdd", true))
    fun setLensOn(ctx: Context, l: Lens, on: Boolean) = p(ctx).edit().putBoolean("on_" + l.key, on).apply()

    // ---- intensidad de la mejora (copia mejorada): 3 presets + porcentaje por lente
    private val ENH_PRESETS = floatArrayOf(0.40f, 0.47f, 0.55f, 0.70f) // suave, intermedio, medio, fuerte
    fun enhancePresetIdx(ctx: Context) = p(ctx).getInt("enhPreset", 1).coerceIn(0, 3)
    fun setEnhancePresetIdx(ctx: Context, i: Int) = p(ctx).edit().putInt("enhPreset", i.coerceIn(0, 3)).apply()
    fun enhanceBaseT(ctx: Context) = ENH_PRESETS[enhancePresetIdx(ctx)]
    fun enhancePresetName(ctx: Context) = arrayOf("suave", "intermedio", "medio", "fuerte")[enhancePresetIdx(ctx)]
    fun enhancePerLens(ctx: Context) = p(ctx).getBoolean("enhPerLens", false)
    fun setEnhancePerLens(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("enhPerLens", on).apply()
    private fun enhLensDef(l: Lens) = when (l) { Lens.MAIN -> 100; Lens.UW -> 90; Lens.TELE -> 90; Lens.FRONT -> 60 }
    fun enhanceLensPct(ctx: Context, l: Lens) = p(ctx).getInt("enh_" + l.key, enhLensDef(l))
    fun setEnhanceLensPct(ctx: Context, l: Lens, v: Int) = p(ctx).edit().putInt("enh_" + l.key, v).apply()
    /** Intensidad final (0..1) de la copia mejorada para este lente. */
    fun enhanceT(ctx: Context, lens: Lens): Float {
        val pct = if (enhancePerLens(ctx)) enhanceLensPct(ctx, lens) else 100
        return (enhanceBaseT(ctx) * pct / 100f).coerceIn(0f, 1f)
    }
    /** Con la mejora activa: true = guarda solo la mejorada (reemplaza el original); false = guarda las dos. */
    fun enhanceReplace(ctx: Context) = p(ctx).getBoolean("enhReplace", false)
    fun setEnhanceReplace(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("enhReplace", on).apply()

    /** Tramos de zoom digital (recorte) con su porcentaje, editables. */
    enum class ZoomBand(val label: String, val key: String, val upTo: Double, val defPct: Int) {
        Z1("Recorte hasta 2x", "zPct1", 2.05, 100), Z2("Recorte 2x a 5x", "zPct2", 5.0, 80),
        Z3("Recorte 5x a 15x", "zPct3", 15.0, 60), Z4("Recorte más de 15x", "zPct4", Double.MAX_VALUE, 40)
    }
    fun zoomPct(ctx: Context, b: ZoomBand) = p(ctx).getInt(b.key, b.defPct)
    fun setZoomPct(ctx: Context, b: ZoomBand, v: Int) = p(ctx).edit().putInt(b.key, v).apply()

    /** Escenas con su porcentaje, editables. */
    enum class SceneKind(val label: String, val why: String, val key: String, val defPct: Int) {
        NIGHT("Noche (muy oscura)", "noche", "sPctNight", 60), LIGHTS("Luces fuertes / contraluz", "luces fuertes", "sPctLights", 80),
        BRIGHT("Escena muy clara", "muy clara", "sPctBright", 80), FLAT("Escena apagada, sin luces", "apagada", "sPctFlat", 120),
        NORMAL("Normal", "normal", "sPctNormal", 100)
    }
    fun scenePct(ctx: Context, k: SceneKind) = p(ctx).getInt(k.key, k.defPct)
    fun setScenePct(ctx: Context, k: SceneKind, v: Int) = p(ctx).edit().putInt(k.key, v).apply()

    fun zoomOn(ctx: Context) = p(ctx).getBoolean("zoomLevel", true)
    fun setZoomOn(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("zoomLevel", on).apply()
    fun sceneOn(ctx: Context) = p(ctx).getBoolean("scene", false)
    fun setScene(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("scene", on).apply()
    /** "stock" (ilumina casi toda la foto, como Motorola) o "luces" (solo cielo, lámparas, reflejos). */
    fun style(ctx: Context) = p(ctx).getString("style", "stock") ?: "stock"
    fun setStyle(ctx: Context, s: String) = p(ctx).edit().putString("style", s).apply()
    /** Mejorar fotos en el automático: además de ajustar el HDR, guarda una copia mejorada (luz/detalle). */
    fun autoEnhance(ctx: Context) = p(ctx).getBoolean("autoEnhance", false)
    fun setAutoEnhance(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("autoEnhance", on).apply()

    // ------------------------------------------------------------------ lente

    /**
     * Lente según el EXIF. Las fotos con Ultra HDR de la stock son siempre de la x1.
     * x0.5: equivalente 35 mm < 18; x3: > 50; frontal: focal real < 4 mm (sensor chico); el resto, x1.
     */
    fun detectLens(src: ByteArray, nativeUhdr: Boolean): Lens {
        if (nativeUhdr) return Lens.MAIN
        return try { lensOf(ExifInterface(ByteArrayInputStream(src))) } catch (_: Exception) { Lens.MAIN }
    }

    /** Lente según el EXIF (verificado con fotos reales: x0.5 = 12 mm eq / 1.83 mm, x1 = 23 / 6.57, x3 = 71 / 13.3). */
    fun lensOf(ex: ExifInterface): Lens {
        val eq = ex.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        val f = ex.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
        return when {
            eq in 1..17 -> Lens.UW
            eq > 50 -> Lens.TELE
            f > 0.0 && f < 4.0 && eq in 18..40 -> Lens.FRONT
            f > 0.0 && f < 4.0 && eq == 0 -> Lens.FRONT
            else -> Lens.MAIN
        }
    }

    // ------------------------------------------------------------------ zoom

    /**
     * Zoom de la foto según el EXIF. Motorola guarda en DigitalZoomRatio el zoom TOTAL que muestra la cámara
     * (0.5 con la x0.5, 2.0 con la x1 a 2x, 25.4 con la x3 a ~25x). El lente sale del equivalente 35 mm ÷ 23 mm
     * (el de la x1), y el recorte real es zoom total ÷ lente.
     */
    class Zoom(val total: Double, val lens: Double, val crop: Double)

    fun zoomOf(ex: ExifInterface): Zoom? {
        val eq = ex.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        if (eq <= 0) return null
        val lensF = eq / 23.0
        val dz = ex.getAttributeDouble(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, 0.0)
        val total = if (dz > 0.0) dz else lensF
        return Zoom(total, lensF, (total / lensF).coerceAtLeast(1.0))
    }

    /** Tramo de zoom según el recorte. */
    fun zoomBand(crop: Double) = ZoomBand.values().first { crop <= it.upTo }

    // ------------------------------------------------------------------ escena

    class Scene(val kind: SceneKind?)

    private fun decodeSmall(src: ByteArray, sample: Int): Bitmap? =
        BitmapFactory.decodeByteArray(src, 0, src.size, BitmapFactory.Options().apply { inSampleSize = sample })

    /**
     * Nivel según la escena (multiplica los pasos de luz):
     *  noche (muy oscura) ×0.6 · contraluz / luces fuertes ×0.8 · escena muy clara ×0.8 · apagada, sin luces ×1.2.
     */
    fun scene(src: ByteArray): Scene {
        val bmp = decodeSmall(src, 16) ?: return Scene(null)
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h); bmp.recycle()
        val hist = IntArray(256)
        var sum = 0L
        for (c in px) {
            val y = ((77 * ((c shr 16) and 255) + 150 * ((c shr 8) and 255) + 29 * (c and 255)) shr 8).coerceIn(0, 255)
            hist[y]++; sum += y
        }
        val n = px.size.coerceAtLeast(1)
        val mean = sum.toDouble() / n
        var acc = 0; var p5 = 0; var p95 = 255
        for (k in 0..255) { acc += hist[k]; if (acc < n * 0.05) p5 = k; if (acc < n * 0.95) p95 = k }
        var clip = 0; for (k in 250..255) clip += hist[k]
        val clipF = clip.toDouble() / n
        return when {
            mean < 50 -> Scene(SceneKind.NIGHT)
            clipF > 0.06 -> Scene(SceneKind.LIGHTS)
            mean > 170 -> Scene(SceneKind.BRIGHT)
            p95 - p5 < 120 && mean in 60.0..150.0 -> Scene(SceneKind.FLAT)
            else -> Scene(SceneKind.NORMAL)
        }
    }

    // ------------------------------------------------------------------ nivel

    /** [steps]: explicación paso a paso de cómo se llegó al nivel (para "Detalle de la foto"). */
    class Plan(val boost: Double, val lens: Lens, val scene: String, val steps: List<String> = emptyList())

    fun levelFor(ctx: Context, src: ByteArray, nativeUhdr: Boolean, baseOverride: Double? = null): Plan {
        val base = baseOverride ?: baseLevel(ctx)
        var stops = ln(base.coerceAtLeast(1.0)) / ln(2.0)
        val steps = mutableListOf<String>()
        steps += "Nivel elegido: ×%.1f (%.2f pasos de luz)".format(base, stops)
        val ex = try { ExifInterface(ByteArrayInputStream(src)) } catch (_: Exception) { null }
        val lens = if (nativeUhdr || ex == null) Lens.MAIN else lensOf(ex)
        val zz = ex?.let { zoomOf(it) }
        steps += "Lente: ${lens.label}" + (if (nativeUhdr) " (trae Ultra HDR de la cámara)" else " (sin Ultra HDR de la cámara: se le agrega)")
        if (perLens(ctx)) {
            val pct = lensPct(ctx, lens)
            stops *= pct / 100.0
            steps += "Nivel por lente ${lens.label}: $pct %"
        }
        var why = ""
        if (zoomOn(ctx) && zz != null) {
            val b = zoomBand(zz.crop)
            val pct = zoomPct(ctx, b)
            if (pct != 100) { stops *= pct / 100.0; why = "zoom %.0fx".format(zz.total) }
            steps += "Zoom %.1fx, recorte %.1fx (%s): %d %%".format(zz.total, zz.crop, b.label.removePrefix("Recorte ").lowercase(), pct)
        } else if (zz != null && zz.crop > 1.05) steps += "Zoom %.1fx (recorte %.1fx): no se tiene en cuenta (apagado)".format(zz.total, zz.crop)
        if (sceneOn(ctx) && stops > 0.0) {
            val k = scene(src).kind
            if (k != null) {
                val pct = scenePct(ctx, k)
                stops *= pct / 100.0
                if (k != SceneKind.NORMAL) why = if (why.isEmpty()) k.why else "$why, ${k.why}"
                steps += "Escena ${k.why}: $pct %"
            }
        }
        if (stops > STOCK_STOPS) steps += "Tope: no pasa de ×4.93 (como la stock)"
        stops = stops.coerceIn(0.0, STOCK_STOPS)
        steps += "Estilo: " + (if (style(ctx) == "luces") "solo las luces" else "como la stock")
        steps += "Nivel final: ×%.2f (%.2f pasos)".format(2.0.pow(stops), stops)
        if (!lensOn(ctx, lens)) steps += "Ojo: el automático tiene el Ultra HDR apagado en ${lens.label}; esto vale si la ajustás a mano."
        return Plan(2.0.pow(stops), lens, why, steps)
    }

    // ------------------------------------------------------------------ armado

    class Result(val bytes: ByteArray, val boost: Double, val lens: Lens, val scene: String, val kind: String,
                 val steps: List<String> = emptyList())

    private fun gainJpeg(primary: ByteArray, lightsOnly: Boolean): ByteArray? {
        val small = decodeSmall(primary, 4) ?: return null // gain map a 1/4, como la stock
        val w = small.width; val h = small.height
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h); small.recycle()
        val gm = GainMapAdder.gainMapFromSmall(px, w, h, lightsOnly)
        for (i in px.indices) { val v = gm[i].toInt() and 255; px[i] = (0xff shl 24) or (v shl 16) or (v shl 8) or v }
        val g = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        val bos = ByteArrayOutputStream()
        g.compress(Bitmap.CompressFormat.JPEG, 90, bos); g.recycle()
        return bos.toByteArray()
    }

    /**
     * Arma la foto con el nivel que corresponde. [allowAdd]: agregar Ultra HDR si no tiene.
     * Devuelve null si no hay nada que hacer (ya está igual o no se puede).
     */
    fun render(ctx: Context, src: ByteArray, allowAdd: Boolean, baseOverride: Double? = null, styleOverride: String? = null,
               lensRules: Boolean = false): Result? {
        val info = UltraHdrTuner.analyze(src)
        val marks = GainMapAdder.marks(src)
        val native = info != null && (marks == null || !marks.added)
        val plan = levelFor(ctx, src, native, baseOverride)
        // automático con el Ultra HDR apagado en este lente
        if (lensRules && !lensOn(ctx, plan.lens)) {
            if (info == null) return null // no tiene y no se le agrega
            if (!native) { val plain = GainMapAdder.strip(src) ?: return null; return Result(plain, 1.0, plan.lens, "", "sacada") }
            // el original de la stock queda en ×1 (sin luz extra): se puede volver a subir cuando quieras
            if (kotlin.math.abs(info.maxBoost - 1.0) < 0.02) return Result(src, 1.0, plan.lens, "", "igual")
            val out = UltraHdrTuner.setMaxBoost(src, 1.0) ?: return null
            return Result(out, 1.0, plan.lens, "", "apagada")
        }
        val st = styleOverride ?: style(ctx)
        val curStyle = marks?.style ?: "stock"
        val stops = ln(plan.boost) / ln(2.0)
        // curva vieja de "solo las luces": se rehace con la nueva
        val oldCurve = marks != null && marks.style == "luces" && marks.curve < GainMapAdder.CURVE_VERSION
        if (info != null && st == curStyle && !oldCurve) {
            // mismo estilo: solo cambia la intensidad, en el lugar
            if (kotlin.math.abs(info.maxBoost - plan.boost) < 0.02) return Result(src, plan.boost, plan.lens, plan.scene, "igual", plan.steps)
            val out = UltraHdrTuner.setMaxBoost(src, plan.boost) ?: return null
            return Result(out, plan.boost, plan.lens, plan.scene, "ajustada", plan.steps)
        }
        val plain = if (info != null) GainMapAdder.strip(src) ?: return null else src
        if (info == null && !allowAdd) return null
        val g = gainJpeg(plain, st == "luces") ?: return null
        val out = GainMapAdder.build(plain, g, stops, added = !native, style = st) ?: return null
        return Result(out, plan.boost, plan.lens, plan.scene, if (info == null) "agregada" else "estilo $st", plan.steps)
    }

    /**
     * Transplanta el bloque EXIF entero (segmento APP1 "Exif") del JPEG [from] al JPEG [to], sin perder
     * ningún campo (orientación, fecha, GPS, cámara, lente, ISO, apertura, maker notes...). Al recomprimir
     * con Bitmap.compress se pierde todo el EXIF; esto lo devuelve completo. Si algo falla, deja [to] como está.
     */
    private fun copyExif(ctx: Context, from: ByteArray, to: ByteArray): ByteArray {
        return try {
            val exif = findApp1Exif(from) ?: return to
            if (to.size < 2 || (to[0].toInt() and 0xff) != 0xFF || (to[1].toInt() and 0xff) != 0xD8) return to
            // insertar después del SOI y, si existe, del APP0 (JFIF) que escribe Bitmap.compress
            var pos = 2
            if (to.size >= pos + 4 && (to[pos].toInt() and 0xff) == 0xFF && (to[pos + 1].toInt() and 0xff) == 0xE0) {
                val len = ((to[pos + 2].toInt() and 0xff) shl 8) or (to[pos + 3].toInt() and 0xff)
                pos += 2 + len
            }
            val out = ByteArrayOutputStream(to.size + exif.size)
            out.write(to, 0, pos); out.write(exif); out.write(to, pos, to.size - pos)
            out.toByteArray()
        } catch (_: Exception) { to }
    }

    /** Devuelve el segmento APP1 "Exif" completo (FF E1 longitud + datos) del JPEG, o null si no tiene. */
    private fun findApp1Exif(j: ByteArray): ByteArray? {
        if (j.size < 4 || (j[0].toInt() and 0xff) != 0xFF || (j[1].toInt() and 0xff) != 0xD8) return null
        var i = 2
        while (i + 4 <= j.size) {
            if ((j[i].toInt() and 0xff) != 0xFF) return null
            val marker = j[i + 1].toInt() and 0xff
            if (marker == 0xDA || marker == 0xD9) return null // SOS/EOI: ya no hay metadatos
            if (marker == 0x01 || marker in 0xD0..0xD7) { i += 2; continue } // marcadores sin longitud
            val len = ((j[i + 2].toInt() and 0xff) shl 8) or (j[i + 3].toInt() and 0xff)
            val segEnd = i + 2 + len
            if (len < 2 || segEnd > j.size) return null
            if (marker == 0xE1 && len >= 8 &&
                j[i + 4] == 'E'.code.toByte() && j[i + 5] == 'x'.code.toByte() &&
                j[i + 6] == 'i'.code.toByte() && j[i + 7] == 'f'.code.toByte()) {
                return j.copyOfRange(i, segEnd)
            }
            i = segEnd
        }
        return null
    }

    /**
     * Copia MEJORADA (luz/detalle, PhotoEnhancer) con el HDR regenerado al nivel que corresponde. No recorta.
     * Devuelve los bytes del archivo mejorado, o null si no se pudo.
     */
    /** Nivel (boost) que llevará la copia mejorada de [src], para nombrarla igual que el original. */
    fun enhancedBoost(ctx: Context, src: ByteArray, baseOverride: Double? = null): Double {
        val info = UltraHdrTuner.analyze(src)
        val native = info != null && (GainMapAdder.marks(src)?.added != true)
        return levelFor(ctx, src, native, baseOverride).boost
    }

    fun renderEnhanced(ctx: Context, src: ByteArray, allowAdd: Boolean,
                       baseOverride: Double? = null, styleOverride: String? = null): ByteArray? {
        val info = UltraHdrTuner.analyze(src)
        val plain = if (info != null) (GainMapAdder.strip(src) ?: return null) else src
        val bmp = BitmapFactory.decodeByteArray(plain, 0, plain.size) ?: return null
        val native = info != null && (GainMapAdder.marks(src)?.added != true)
        val plan = levelFor(ctx, src, native, baseOverride)
        val enhBmp = PhotoEnhancer.enhance(bmp, enhanceT(ctx, plan.lens)); bmp.recycle()
        val bos = ByteArrayOutputStream()
        enhBmp.compress(Bitmap.CompressFormat.JPEG, 95, bos); enhBmp.recycle()
        val enhPlain = copyExif(ctx, plain, bos.toByteArray())
        if (info == null && !allowAdd) return enhPlain
        val st = styleOverride ?: style(ctx)
        val stops = ln(plan.boost) / ln(2.0)
        val g = gainJpeg(enhPlain, st == "luces") ?: return enhPlain
        return GainMapAdder.build(enhPlain, g, stops, added = true, style = st) ?: enhPlain
    }

    /**
     * Volver a como la guardó la cámara: las que tenían Ultra HDR original vuelven a ×4.93 con la curva de la
     * stock; a las que se lo agregó esta app se les saca. Null si ya está así.
     */
    fun revert(src: ByteArray): ByteArray? {
        val info = UltraHdrTuner.analyze(src) ?: return null
        val marks = GainMapAdder.marks(src)
        if (marks == null) {
            if (kotlin.math.abs(info.maxBoost - STOCK_BOOST) < 0.02) return null
            return UltraHdrTuner.setMaxBoost(src, STOCK_BOOST)
        }
        val plain = GainMapAdder.strip(src) ?: return null
        if (marks.added) return plain
        // original de la stock al que se le cambió el estilo: se rehace con la curva de la stock (igual al 98 %)
        val g = gainJpeg(plain, false) ?: return null
        return GainMapAdder.build(plain, g, STOCK_STOPS, added = false, style = "stock")
    }
}
