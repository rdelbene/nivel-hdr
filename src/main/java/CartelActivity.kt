package com.rdelbene.nivelhdr

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Ajustes del cartel que aparece sobre la cámara, y las últimas fotos medidas. */
class CartelActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val gris = Color.rgb(185, 185, 185)
    private val ambar = Color.rgb(255, 190, 60)
    private val verde = Color.rgb(0, 224, 150)
    private var fotos: List<Cartel.Registro> = emptyList()
    private var scroll: ScrollView? = null
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }
    override fun onResume() { super.onResume(); armar() }
    override fun onPause() { main.removeCallbacksAndMessages(null); super.onPause() }

    // ------------------------------------------------------------------ piezas

    private fun texto(en: LinearLayout, t: String, size: Float = 14f, color: Int = gris, negrita: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(4))
        if (negrita) typeface = Typeface.DEFAULT_BOLD
        en.addView(this)
    }

    private fun boton(en: LinearLayout, t: String, f: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setOnClickListener { f() }; en.addView(this)
    }

    private fun tarjeta(en: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(Color.rgb(34, 34, 34)) }
        en.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    private fun llave(en: LinearLayout, t: String, on: Boolean, f: (Boolean) -> Unit) = Switch(this).apply {
        text = t; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
        isChecked = on; setPadding(0, dp(6), 0, dp(6))
        setOnCheckedChangeListener { _, v -> f(v) }
        en.addView(this)
    }

    /** Parte de una tarjeta que solo se ve si el aviso está prendido. */
    private fun detalle(en: LinearLayout, visible: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; visibility = if (visible) View.VISIBLE else View.GONE; en.addView(this)
    }

    private fun barra(en: LinearLayout, pasos: Int, actual: Int, cambia: (Int) -> Unit) = SeekBar(this).apply {
        max = pasos - 1; progress = actual; setPadding(dp(12), dp(10), dp(12), dp(10))
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, v: Int, usuario: Boolean) { if (usuario) cambia(v) }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        en.addView(this)
    }

    private fun extremos(en: LinearLayout, izq: String, der: String) {
        val f = LinearLayout(this)
        f.addView(TextView(this).apply { text = izq; textSize = 12f; setTextColor(gris) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        f.addView(TextView(this).apply { text = der; textSize = 12f; setTextColor(gris); gravity = Gravity.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        en.addView(f)
    }

    private fun opciones(en: LinearLayout, ops: List<Pair<String, String>>, actual: Int, cambia: (Int) -> Unit) {
        val g = RadioGroup(this)
        ops.forEachIndexed { i, (t, d) ->
            g.addView(RadioButton(this).apply {
                id = i + 1; textSize = 15f; setTextColor(Color.WHITE); setPadding(dp(6), dp(6), 0, dp(6))
                text = if (d.isEmpty()) t else android.text.SpannableString("$t\n$d").apply {
                    setSpan(android.text.style.RelativeSizeSpan(0.85f), t.length, length, 0)
                    setSpan(android.text.style.ForegroundColorSpan(gris), t.length, length, 0)
                }
            })
        }
        g.check(actual + 1)
        g.setOnCheckedChangeListener { _, id -> if (id > 0) cambia(id - 1) }
        en.addView(g)
    }

    /** Dibujo de una foto vertical con un cuadrado que ocupa el porcentaje elegido. */
    private class Muestra(ctx: Context, val fondo: Int, val mancha: Int) : View(ctx) {
        var pct = 2f; set(v) { field = v; invalidate() }
        private val pin = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            pin.color = fondo; c.drawRoundRect(0f, 0f, w, h, w * .06f, w * .06f, pin)
            val area = w * h * pct / 100f
            var lado = sqrt(area); var alto = lado
            if (lado > w * .86f) { lado = w * .86f; alto = area / lado }
            pin.color = mancha; c.drawRect((w - lado) / 2, h * .06f, (w + lado) / 2, h * .06f + alto, pin)
        }
    }

    /** Barra de porcentaje con el dibujo al lado y cuántas de las últimas fotos habrían dado aviso. */
    private fun porcentaje(en: LinearLayout, pasos: List<Float>, actual: Float, clave: String, color: String, fondo: Int, mancha: Int,
                           ejemplo: (Float) -> String, valor: (Cartel.Registro) -> Float) {
        val fila = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, 0) }
        val dibujo = Muestra(this, fondo, mancha)
        fila.addView(dibujo, LinearLayout.LayoutParams(dp(72), dp(96)))
        val lado = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        val t1 = texto(lado, "", 16f, Color.WHITE, true)
        val t2 = texto(lado, "", 13f)
        fila.addView(lado, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        en.addView(fila)
        fun ver(v: Float): String {
            dibujo.pct = v
            t1.text = "Avisa desde el ${Cartel.pct(v)} de la foto"
            t2.text = "Como el cuadrado $color del dibujo: ${ejemplo(v)}."
            return cuantas { valor(it) >= v }
        }
        val i0 = pasos.indices.minByOrNull { kotlin.math.abs(pasos[it] - actual) } ?: 0
        val primera = ver(pasos[i0])
        var t3: TextView? = null
        barra(en, pasos.size, i0) { i -> Cartel.setNum(this, clave, pasos[i]); val s = ver(pasos[i]); t3?.text = s }
        extremos(en, "← Avisa más seguido", "Avisa menos →")
        t3 = texto(en, primera, 13f, verde)
    }

    private fun cuantas(f: (Cartel.Registro) -> Boolean): String {
        val m = fotos.filter { it.medida }
        if (m.isEmpty()) return "Sacá algunas fotos y acá vas a ver en cuántas avisaría."
        val n = m.count(f)
        return "De tus últimas ${m.size} fotos, " + (if (n == 0) "no avisaría en ninguna." else "avisaría en $n.")
    }

    // ------------------------------------------------------------------ pantalla

    private fun armar() {
        // las que se mandaron a la papelera o se borraron no se listan; si se recuperan, vuelven solas
        val todas = Cartel.registro(this)
        val estado = Cartel.estado(this, todas)
        fotos = if (estado == null) todas else todas.filter { it.id in estado.first }
        val enPapelera = if (estado == null) 0 else todas.count { it.id in estado.second }
        val y = scroll?.scrollY ?: 0
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(32)) }

        texto(box, "Cartel al sacar fotos", 22f, Color.WHITE, true)
        texto(box, "Después de cada foto, un cartel sobre la cámara te dice cómo salió, así la podés repetir en el momento. No modifica la foto.")
        llave(tarjeta(box), "Mostrar el cartel", Cartel.isOn(this)) {
            Cartel.setOn(this, it)
            if (it && !Cartel.canShow(this)) pedirPermiso()
        }
        if (!AutoHdr.isOn(this) || !AutoHdr.canWrite())
            texto(box, "⚠ El Automático de Nivel HDR está apagado. Prendelo en la pantalla principal: el cartel lo necesita para enterarse de cada foto.", 14f, ambar)
        if (!Cartel.canShow(this)) {
            texto(box, "⚠ Falta el permiso \"Mostrar sobre otras apps\".", 14f, ambar)
            boton(box, "Dar el permiso") { pedirPermiso() }
        }

        titulo(box, "Qué querés que te avise")

        aviso(box, Cartel.Tipo.QUEMADA, "Quemada", "Partes que quedaron en blanco total, sin ningún detalle: un cielo, una ventana, una lámpara.") { d ->
            porcentaje(d, Cartel.PASOS_QUEMADA, Cartel.limQuemada(this), "limQuemada", "blanco", Color.rgb(75, 95, 120), Color.WHITE, {
                when { it <= 1f -> "una lámpara o un reflejo"; it <= 3f -> "una ventana chica al fondo"
                    it <= 7f -> "una ventana o un pedazo de cielo"; else -> "buena parte del cielo" }
            }) { it.quemado }
        }
        aviso(box, Cartel.Tipo.MOVIDA, "Movida o fuera de foco", "Se movió el celular, se movió lo que fotografiaste o enfocó mal.") { d ->
            var t: TextView? = null
            fun cuenta(op: Int) = cuantas { Cartel.movida(this, it.nitidez, op) }
            opciones(d, listOf(
                "Solo si está muy movida" to "Casi nunca avisa de más, pero deja pasar movimientos chicos.",
                "Cuando se nota (recomendado)" to "Se ve movida al mirarla en la pantalla.",
                "También si está apenas movida" to "Para fotos que vas a ampliar o recortar. A veces avisa en fotos que están bien."
            ), Cartel.movida(this)) { Cartel.setOpcion(this, "movida", it); t?.text = cuenta(it) }
            t = texto(d, cuenta(Cartel.movida(this)), 13f, verde)
        }
        aviso(box, Cartel.Tipo.OSCURA, "Muy oscura", "Partes que quedaron en negro total. De noche es normal: un cielo negro también cuenta.") { d ->
            porcentaje(d, Cartel.PASOS_OSCURA, Cartel.limOscura(this), "limOscura", "negro", Color.rgb(110, 110, 110), Color.BLACK, {
                when { it <= 15f -> "un rincón en sombra"; it <= 30f -> "un cielo de noche chico"; else -> "casi media foto o más" }
            }) { it.negro }
        }
        aviso(box, Cartel.Tipo.BIEN, "Bien", "Cartel verde cuando no hay problemas. Si lo apagás, solo aparece cuando algo salió mal.") { }

        titulo(box, "Cuánto tiempo se ve")
        val tj = tarjeta(box)
        tiempo(tj, "Cuando está bien", Cartel.segBien(this), "segBien")
        tiempo(tj, "Cuando hay un problema", Cartel.segAviso(this), "segAviso")
        texto(tj, "Pasado ese tiempo se va solo. Si sacás otra foto antes, lo reemplaza el cartel nuevo.", 13f)

        titulo(box, "Dónde aparece")
        opciones(tarjeta(box), listOf("Arriba" to "", "Al medio" to "", "Abajo, sobre el botón de disparo" to ""), Cartel.lugar(this)) {
            Cartel.setOpcion(this, "lugar", it)
            probar(listOf(Cartel.Tipo.BIEN to "Acá"), false)
        }

        titulo(box, "Vibración y toque")
        val tv = tarjeta(box)
        llave(tv, "Vibrar si salió mal", Cartel.vibra(this)) { Cartel.setSi(this, "vibrar", it) }
        texto(tv, "Un toque: quemada. Dos toques: movida. Uno largo: muy oscura.", 13f)
        llave(tv, "Al tocar el cartel, ver la foto", Cartel.abreFoto(this)) { Cartel.setSi(this, "abrir", it) }
        texto(tv, "La abre en grande con las zonas quemadas marcadas, el histograma y el botón para descartarla. Apagado: tocarlo solo lo cierra.", 13f)

        boton(box, "Probar todos los carteles") {
            probar(listOf(Cartel.Tipo.BIEN to "Bien", Cartel.Tipo.QUEMADA to "Quemada 4 %", Cartel.Tipo.MOVIDA to "Movida", Cartel.Tipo.OSCURA to "Muy oscura")
                .filter { Cartel.avisa(this, it.first) }, true)
        }

        titulo(box, "Últimas fotos")
        if (enPapelera > 0) texto(box, (if (enPapelera == 1) "1 foto está en la papelera y no se muestra."
            else "$enPapelera fotos están en la papelera y no se muestran.") + " Si la recuperás, vuelve a aparecer acá.", 13f, ambar)
        if (fotos.isEmpty()) texto(box, if (todas.isEmpty()) "Todavía no hay ninguna." else "No queda ninguna para mostrar.")
        else {
            texto(box, "Tocá una para verla con las zonas marcadas.", 13f)
            val hora = SimpleDateFormat("dd/MM HH:mm", Locale.US)
            for (r in fotos) {
                val c = tarjeta(box)
                texto(c, "${r.texto}  ·  ${hora.format(Date(r.cuando))}", 15f, Color.WHITE, true)
                if (r.medida) texto(c, "Blanco ${Cartel.pct(r.quemado)} · Negro ${Cartel.pct(r.negro)} · Nitidez " +
                    (if (r.nitidez < 0) "sin datos" else "%.2f".format(r.nitidez)) + " · tardó %.1f s".format(r.seg), 13f)
                if (r.error != null) texto(c, "Problema: ${r.error}", 13f, ambar)
                c.setOnClickListener { startActivity(Intent(this, VerFotoActivity::class.java).putExtra("id", r.id)) }
            }
            boton(box, "Vaciar esta lista (no borra fotos)") { Cartel.borrarRegistro(this); armar() }
        }

        scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(18, 18, 18)); fitsSystemWindows = true; addView(box)
            post { scrollTo(0, y) }
        }
        setContentView(scroll)
    }

    private fun titulo(en: LinearLayout, t: String) { texto(en, t, 18f, Color.WHITE, true).setPadding(0, dp(22), 0, 0) }

    private fun aviso(en: LinearLayout, tipo: Cartel.Tipo, nombre: String, que: String, cuerpo: (LinearLayout) -> Unit) {
        val c = tarjeta(en)
        var d: LinearLayout? = null
        llave(c, nombre, Cartel.avisa(this, tipo)) { Cartel.setSi(this, tipo.clave, it); d?.visibility = if (it) View.VISIBLE else View.GONE }
        texto(c, que, 13f)
        d = detalle(c, Cartel.avisa(this, tipo))
        cuerpo(d)
    }

    /** De 1 a 10 segundos, de a medio segundo. */
    private fun tiempo(en: LinearLayout, nombre: String, actual: Float, clave: String) {
        fun s(v: Float) = nombre + ": " + (if (v % 1f == 0f) "%.0f".format(v) else "%.1f".format(v)) + (if (v == 1f) " segundo" else " segundos")
        val t = texto(en, s(actual), 15f, Color.WHITE, true)
        barra(en, 19, ((actual - 1f) * 2).roundToInt()) { val v = 1f + it / 2f; Cartel.setNum(this, clave, v); t.text = s(v) }
    }

    private fun probar(lista: List<Pair<Cartel.Tipo, String>>, vibrar: Boolean) {
        if (!Cartel.canShow(this)) { pedirPermiso(); return }
        main.removeCallbacksAndMessages(null)
        val app = applicationContext
        var t = 0L
        for ((tipo, s) in lista) {
            main.postDelayed({
                Cartel.mostrar(app, tipo, s)?.let { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
                if (vibrar) Cartel.vibrar(app, tipo)
            }, t)
            t += (Cartel.segundos(this, tipo) * 1000).toLong() + 400
        }
    }

    private fun pedirPermiso() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { Toast.makeText(this, "Buscalo en Ajustes → Apps → Acceso especial", Toast.LENGTH_LONG).show() }
    }
}
