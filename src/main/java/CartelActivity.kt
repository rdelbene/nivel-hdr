package com.rdelbene.nivelhdr

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Pantalla del cartel (prueba): prenderlo, darle el permiso, ver los tres carteles y el registro de las últimas fotos. */
class CartelActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onResume() { super.onResume(); armar() }

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }

    private fun armar() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(30)) }
        fun texto(t: String, size: Float = 14f, color: Int = Color.LTGRAY) = TextView(this).apply {
            text = t; textSize = size; setTextColor(color); setPadding(0, dp(6), 0, dp(6))
        }.also { box.addView(it) }
        fun boton(t: String, f: () -> Unit) = Button(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }.also { box.addView(it) }

        texto("Cartel al sacar fotos (prueba)", 22f, Color.WHITE).typeface = Typeface.DEFAULT_BOLD
        texto("Después de cada foto aparece encima de la cámara: Bien, Quemada o Movida. No modifica la foto. Tocalo para cerrarlo.")

        box.addView(Switch(this).apply {
            text = "Mostrar el cartel"; textSize = 17f; isChecked = Cartel.isOn(this@CartelActivity)
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, v ->
                Cartel.setOn(this@CartelActivity, v)
                if (v && !Cartel.canShow(this@CartelActivity)) pedirPermiso()
            }
        })
        if (!AutoHdr.isOn(this) || !AutoHdr.canWrite())
            texto("⚠ El Automático de Nivel HDR está apagado. Prendelo en la pantalla principal: el cartel lo necesita para enterarse de cada foto.", 14f, Color.rgb(255, 190, 60))
        if (!Cartel.canShow(this)) {
            texto("⚠ Falta el permiso \"Mostrar sobre otras apps\".", 14f, Color.rgb(255, 190, 60))
            boton("Dar el permiso") { pedirPermiso() }
        }

        boton("Ver los tres carteles") {
            if (!Cartel.canShow(this)) pedirPermiso() else {
                val app = applicationContext
                val t = listOf(Cartel.Tipo.BIEN to "Bien", Cartel.Tipo.QUEMADA to "Quemada 4 %", Cartel.Tipo.MOVIDA to "Movida")
                t.forEachIndexed { i, (tipo, s) -> main.postDelayed({
                    Cartel.mostrar(app, tipo, s)?.let { e -> Toast.makeText(app, e, Toast.LENGTH_LONG).show() }
                }, i * 2000L) }
            }
        }
        sensibilidad(box, "Avisar quemada", "quemada", Cartel.QUEMADA)
        sensibilidad(box, "Avisar movida", "movida", Cartel.MOVIDA)

        texto("Últimas fotos", 17f, Color.WHITE).typeface = Typeface.DEFAULT_BOLD
        val reg = Cartel.registro(this)
        texto(if (reg.isEmpty()) "Todavía no hay ninguna." else reg, 13f).setTextIsSelectable(true)
        if (reg.isNotEmpty()) boton("Borrar esta lista") { Cartel.borrarRegistro(this); armar() }

        setContentView(ScrollView(this).apply { setBackgroundColor(Color.rgb(18, 18, 18)); fitsSystemWindows = true; addView(box) })
    }

    private fun sensibilidad(box: LinearLayout, titulo: String, clave: String, ops: List<Pair<String, Float>>) {
        box.addView(Button(this).apply {
            isAllCaps = false
            text = "$titulo: ${ops[Cartel.nivel(this@CartelActivity, clave)].first} ▾"
            setOnClickListener {
                AlertDialog.Builder(this@CartelActivity).setTitle(titulo)
                    .setSingleChoiceItems(ops.map { it.first }.toTypedArray(), Cartel.nivel(this@CartelActivity, clave)) { d, i ->
                        Cartel.setNivel(this@CartelActivity, clave, i); d.dismiss(); armar()
                    }.show()
            }
        })
    }

    private fun pedirPermiso() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { Toast.makeText(this, "Buscalo en Ajustes → Apps → Acceso especial", Toast.LENGTH_LONG).show() }
    }
}
