package com.rdelbene.nivelhdr

import android.graphics.Bitmap
import kotlin.math.pow

/*
 * Mejora de luz/detalle de una foto (la "copia mejorada" del automático y del modo manual). Trabaja sobre la
 * imagen principal SDR (no toca el gain map: el HDR se regenera después, en HdrEngine). Todo en Kotlin puro,
 * sin librerías externas.
 *
 * Qué hace, con intensidad t (0..1, por defecto 0.55):
 *  1) contraste local (unsharp de radio grande sobre la luz): da volumen, abre sombras sin aplanar — como un
 *     CLAHE simple, calculado a 1/4 para no gastar memoria ni tiempo.
 *  2) curva de sombras/luces: levanta las sombras y protege las luces (no quema).
 *  3) aplica la nueva luz al color por proporción y lo sube con VIBRANCE: realza los colores apagados,
 *     respeta los que ya están vivos y los tonos de piel, y deja el gris gris (respeta el tono/Pantone).
 *  4) nitidez fina (unsharp de radio 1).
 *
 * No recorta: el Bitmap sale del mismo tamaño que entró.
 */
object PhotoEnhancer {

    /** Intensidad por defecto (elegida comparando suave/medio con fotos reales). */
    const val DEFAULT_T = 0.55f

    fun enhance(src: Bitmap, t: Float = DEFAULT_T): Bitmap {
        val w = src.width; val h = src.height; val n = w * h
        val px = IntArray(n)
        src.getPixels(px, 0, w, 0, 0, w, h)

        // luz original (0..255)
        val lum = FloatArray(n)
        for (i in 0 until n) {
            val p = px[i]
            lum[i] = 0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)
        }

        // 1) contraste local: luz menos su versión muy borrosa (base), calculada a 1/4
        val base = blurQuarter(lum, w, h, (minOf(w, h) / 20).coerceIn(8, 80))
        val localAmt = 0.35f * t

        // 2) curva sombras/luces como LUT (sobre 0..255)
        val lut = FloatArray(256)
        for (k in 0..255) {
            val x = k / 255.0
            val shadow = x.pow(1.0 - 0.18 * t)
            val highl = 1.0 - (1.0 - x).pow(1.0 + 0.18 * t)
            lut[k] = (((1 - x) * shadow + x * highl) * 255.0).toFloat()
        }

        // 3) nueva luz = curva( luz + contraste local ), aplicada al color por proporción.
        //    El color sube con VIBRANCE: factor mayor en los colores apagados y ~1 en los ya vivos; los tonos
        //    cálidos (piel, madera) reciben la mitad y los verdes un toque más. Como escala la desviación
        //    respecto a la luz, el gris queda gris (no amplifica ruido de color).
        val vibAmt = 0.8f * t
        val newLum = FloatArray(n)
        for (i in 0 until n) {
            val lc = (lum[i] + localAmt * (lum[i] - base[i])).coerceIn(0f, 255f)
            val nl = lut[lc.toInt().coerceIn(0, 255)]
            newLum[i] = nl
            val k = nl / lum[i].coerceAtLeast(1f)
            val p = px[i]
            val r0 = ((p shr 16) and 255) * k
            val g0 = ((p shr 8) and 255) * k
            val b0 = (p and 255) * k
            val mx = maxOf(r0, maxOf(g0, b0))
            val mn = minOf(r0, minOf(g0, b0))
            val sat01 = if (mx > 1f) (mx - mn) / mx else 0f
            var vib = 1f + vibAmt * (1f - sat01)                                  // apagado sube, vivo casi nada
            if (r0 >= g0 && r0 >= b0 && g0 >= b0) vib = 1f + (vib - 1f) * 0.5f     // cálidos/piel: mitad
            else if (g0 >= r0 && g0 >= b0) vib = 1f + (vib - 1f) * 1.08f           // verdes: un toque más
            val r = nl + (r0 - nl) * vib
            val g = nl + (g0 - nl) * vib
            val b = nl + (b0 - nl) * vib
            px[i] = (0xff shl 24) or
                (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or
                b.toInt().coerceIn(0, 255)
        }

        // 4) nitidez fina: unsharp de radio 1 sobre la luz (barato), aplicado como realce de contraste
        val amt = 0.10f + 0.20f * t
        val blurFine = boxBlur1(newLum, w, h)
        for (i in 0 until n) {
            val add = amt * (newLum[i] - blurFine[i])      // +/- realce de borde en niveles de luz
            if (add == 0f) continue
            val p = px[i]
            val r = (((p shr 16) and 255) + add).toInt().coerceIn(0, 255)
            val g = (((p shr 8) and 255) + add).toInt().coerceIn(0, 255)
            val b = ((p and 255) + add).toInt().coerceIn(0, 255)
            px[i] = (0xff.toInt() shl 24) or (r shl 16) or (g shl 8) or b
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    /** Blur fuerte a 1/4 de resolución (decima, box-blur separable, reexpande). Ahorra memoria y tiempo. */
    private fun blurQuarter(lum: FloatArray, w: Int, h: Int, radiusFull: Int): FloatArray {
        val sw = (w + 3) / 4; val sh = (h + 3) / 4
        val small = FloatArray(sw * sh)
        for (y in 0 until sh) {
            val sy = (y * 4).coerceAtMost(h - 1)
            for (x in 0 until sw) {
                val sx = (x * 4).coerceAtMost(w - 1)
                small[y * sw + x] = lum[sy * w + sx]
            }
        }
        val r = (radiusFull / 4).coerceAtLeast(1)
        val blurred = boxBlurSep(small, sw, sh, r)
        // reexpandir a tamaño completo (vecino más cercano: suficiente para una base muy borrosa)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val yy = (y / 4).coerceAtMost(sh - 1)
            for (x in 0 until w) {
                out[y * w + x] = blurred[yy * sw + (x / 4).coerceAtMost(sw - 1)]
            }
        }
        return out
    }

    private fun boxBlur1(src: FloatArray, w: Int, h: Int) = boxBlurSep(src, w, h, 1)

    /** Box blur separable O(n) con suma deslizante. Devuelve un array nuevo. */
    private fun boxBlurSep(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(src.size)
        val den = (2 * r + 1).toFloat()
        // horizontal
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (x in -r..r) sum += src[row + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / den
                val add = src[row + (x + r + 1).coerceIn(0, w - 1)]
                val sub = src[row + (x - r).coerceIn(0, w - 1)]
                sum += add - sub
            }
        }
        // vertical
        val out = FloatArray(src.size)
        for (x in 0 until w) {
            var sum = 0f
            for (y in -r..r) sum += tmp[y.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / den
                val add = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                val sub = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                sum += add - sub
            }
        }
        return out
    }
}
