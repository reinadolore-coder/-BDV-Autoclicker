package com.bdv.autoclicker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.content.ComponentName
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var amount: EditText
    private lateinit var bcvRate: EditText
    private lateinit var result: TextView
    private val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 32, 28, 24)
            setBackgroundColor(0xFFF4F6F8.toInt())
        }
        fun label(value: String, size: Float = 16f) = TextView(this).apply {
            text = value; textSize = size; setTextColor(0xFF243447.toInt())
            setPadding(0, 12, 0, 6)
        }
        root.addView(label("BDV AUTOCLICKER", 24f))
        root.addView(label("Preparación de compra de divisas"))
        amount = EditText(this).apply {
            hint = "Monto solicitado en USD (ej. 500)"
            inputType = 8194
            setText("500")
        }
        bcvRate = EditText(this).apply {
            hint = "Tasa BCV (Bs por USD)"
            inputType = 8194
        }
        root.addView(label("Monto objetivo (USD)")); root.addView(amount, match())
        root.addView(label("Tasa BCV vigente (Bs/USD)")); root.addView(bcvRate, match())
        root.addView(label("Recargo configurado: 0,5 %"))
        result = label("Introduce la tasa BCV para calcular el total.")
        root.addView(result, match())
        val calculate = Button(this).apply {
            text = "CALCULAR TOTAL"
            setOnClickListener { calculateTotal() }
        }
        root.addView(calculate, match())
        val start = Button(this).apply {
            text = "START — ACTIVAR / ABRIR BDV"
            setOnClickListener {
                val rate = bcvRate.text.toString().trim().replace(',', '.').toDoubleOrNull()
                if (rate == null || rate <= 0) {
                    result.text = "Introduce una tasa BCV vigente antes de iniciar."
                } else {
                    calculateTotal()
                    if (isObserverEnabled()) {
                        val bdvIntent = packageManager.getInstalledApplications(0)
                            .asSequence()
                            .filter { it.packageName != packageName && it.packageName.contains("bdv", ignoreCase = true) }
                            .mapNotNull { packageManager.getLaunchIntentForPackage(it.packageName) }
                            .firstOrNull()
                        if (bdvIntent != null) startActivity(bdvIntent)
                        else result.text = "No encuentro BDVApp instalada. Ábrela manualmente; el observador seguirá activo."
                    } else {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                }
            }
        }
        root.addView(start, match())
        root.addView(label("Activa «BDV Autoclicker» en Accesibilidad. Android exige que lo habilites manualmente. La huella la valida Android contigo. La app no captura claves, PIN ni códigos, y se detiene antes de confirmar la compra.", 13f), match())
        setContentView(root)
    }

    private fun isObserverEnabled(): Boolean {
        val expected = ComponentName(this, BdvAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun calculateTotal() {
        val usd = amount.text.toString().trim().replace(',', '.').toDoubleOrNull()
        val rate = bcvRate.text.toString().trim().replace(',', '.').toDoubleOrNull()
        result.text = if (usd == null || rate == null || usd <= 0 || rate <= 0) {
            "Revisa el monto y la tasa BCV."
        } else {
            "Total estimado: Bs. ${fmt.format(usd * rate * 1.005)}\nIncluye 0,5 % adicional. La tasa debe verificarse con BCV."
        }
    }

    private fun match() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
