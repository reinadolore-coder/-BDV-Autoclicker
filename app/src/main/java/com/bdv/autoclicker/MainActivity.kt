package com.bdv.autoclicker

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var amount: EditText
    private lateinit var bcvRate: EditText
    private lateinit var result: TextView
    private lateinit var rateStatus: TextView
    private lateinit var limitStatus: TextView
    private var detectedLimitUsd: Double? = null
    private val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
    private val rateEndpoint = "https://bcv.today/api/v1/rate.json"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 32, 28, 24)
            setBackgroundColor(0xFFF4F6F8.toInt())
        }
        fun label(value: String, size: Float = 16f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(0xFF243447.toInt())
            setPadding(0, 12, 0, 6)
        }

        root.addView(label("BDV AUTOCLICKER", 24f))
        root.addView(label("Preparación asistida de compra de divisas"))
        amount = EditText(this).apply {
            hint = "Monto objetivo en USD (ej. 500)"
            inputType = 8194
            setText("500")
        }
        bcvRate = EditText(this).apply {
            hint = "Tasa BCV (Bs por USD)"
            inputType = 8194
        }
        root.addView(label("Tu objetivo (USD)"))
        root.addView(amount, match())
        root.addView(label("Tasa BCV vigente (Bs/USD)"))
        root.addView(bcvRate, match())

        rateStatus = label("Consultando tasa BCV…", 13f)
        root.addView(rateStatus, match())
        root.addView(Button(this).apply {
            text = "ACTUALIZAR TASA BCV"
            setOnClickListener { fetchBcvRate() }
        }, match())

        limitStatus = label("Límite BDV: aún no detectado. Abre la pantalla de compra en BDV.", 14f)
        root.addView(limitStatus, match())
        root.addView(Button(this).apply {
            text = "ACTUALIZAR LÍMITE DETECTADO"
            setOnClickListener { readDetectedLimit(); calculateTotal() }
        }, match())

        root.addView(label("Recargo configurado: 0,5 %"))
        result = label("Introduce el monto y verifica la tasa.")
        root.addView(result, match())
        root.addView(Button(this).apply {
            text = "CALCULAR TOTAL"
            setOnClickListener { readDetectedLimit(); calculateTotal() }
        }, match())

        root.addView(Button(this).apply {
            text = "START — ABRIR BDV"
            setOnClickListener {
                val rate = parseAmount(bcvRate.text.toString())
                if (rate == null || rate <= 0) {
                    result.text = "No hay una tasa válida. Actualiza la tasa BCV antes de iniciar."
                } else if (!isObserverEnabled()) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } else {
                    readDetectedLimit()
                    calculateTotal()
                    val launchIntent = packageManager.getInstalledApplications(0)
                        .asSequence()
                        .filter { it.packageName != packageName &&
                            (it.packageName.contains("bdv", true) || it.packageName.contains("venezuela", true)) }
                        .mapNotNull { packageManager.getLaunchIntentForPackage(it.packageName) }
                        .firstOrNull()
                    if (launchIntent != null) startActivity(launchIntent)
                    else result.text = "No encuentro la app BDV instalada. Ábrela manualmente."
                }
            }
        }, match())

        root.addView(label(
            "La app detecta únicamente etiquetas visibles no editables. No lee claves, PIN, OTP, huellas ni campos privados; no rellena ni confirma operaciones. Completa los datos y valida la huella directamente en BDV. La tasa procede de BCV Today, servicio independiente y no API oficial; verifica la fecha valor.",
            13f
        ), match())

        setContentView(root)
        readDetectedLimit()
        fetchBcvRate()
    }

    override fun onResume() {
        super.onResume()
        if (::limitStatus.isInitialized) {
            readDetectedLimit()
            if (::result.isInitialized && ::amount.isInitialized && ::bcvRate.isInitialized) calculateTotal()
        }
    }

    private fun readDetectedLimit() {
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val raw = prefs.getString("limit_text", null)
        detectedLimitUsd = prefs.getString("limit_usd", null)
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        limitStatus.text = if (detectedLimitUsd != null) {
            "Límite detectado en BDV: $raw USD."
        } else {
            "Límite BDV: aún no detectado. Abre la pantalla de compra en BDV."
        }
    }

    private fun parseAmount(input: String): Double? {
        var value = input.trim().replace(" ", "").replace("$", "")
        if (value.isEmpty()) return null
        value = when {
            value.contains(',') && value.contains('.') ->
                if (value.lastIndexOf(',') > value.lastIndexOf('.'))
                    value.replace(".", "").replace(',', '.') else value.replace(",", "")
            value.contains(',') -> value.replace(',', '.')
            else -> value
        }
        return value.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun fetchBcvRate() {
        rateStatus.text = "Consultando tasa BCV…"
        Thread {
            var rate: Double? = null
            var date = "sin fecha"
            var error: String? = null
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(rateEndpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Accept", "application/json")
                }
                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("HTTP ${connection.responseCode}")
                }
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                rate = json.optDouble("USD").takeIf { it.isFinite() && it > 0 }
                date = json.optString("effective_date", json.optString("date", "sin fecha"))
                if (rate == null) error = "La respuesta no contiene una tasa USD válida."
            } catch (e: Exception) {
                error = e.message ?: "No se pudo consultar la tasa."
            } finally {
                connection?.disconnect()
            }
            runOnUiThread {
                if (rate != null) {
                    bcvRate.setText(rate.toString())
                    rateStatus.text = "Tasa recibida · fecha valor: $date · fuente independiente BCV Today"
                    calculateTotal()
                } else {
                    rateStatus.text = "No se pudo actualizar la tasa: $error"
                    result.text = "Actualiza la tasa antes de continuar."
                }
            }
        }.start()
    }

    private fun calculateTotal() {
        val requested = parseAmount(amount.text.toString())
        val rate = parseAmount(bcvRate.text.toString())
        if (requested == null || rate == null || requested <= 0 || rate <= 0) {
            result.text = "Revisa el monto y la tasa BCV."
            return
        }
        val effective = detectedLimitUsd?.let { minOf(requested, it) } ?: requested
        val warning = if (detectedLimitUsd == null) {
            "\nAviso: límite BDV no detectado; cálculo basado solo en tu objetivo."
        } else {
            "\nMonto aplicado: ${fmt.format(effective)} USD."
        }
        result.text = "Total estimado: Bs. ${fmt.format(effective * rate * 1.005)}\nIncluye 0,5 % adicional.$warning\nVerifica saldo, tasa y datos en BDV antes de confirmar."
    }

    private fun isObserverEnabled(): Boolean {
        val expected = ComponentName(this, BdvAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun match() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
