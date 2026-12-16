package com.bdv.autoclicker

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var amount: EditText
    private lateinit var bcvRate: EditText
    private lateinit var result: TextView
    private lateinit var rateStatus: TextView
    private lateinit var limitStatus: TextView
    private lateinit var calculateButton: Button
    private var detectedLimitUsd: Double? = null
    private var rateVerifiedToday = false
    private val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
    private val rateEndpoint = "https://bcv.today/api/v1/rate.json"

    private val navy = Color.rgb(12, 27, 53)
    private val blue = Color.rgb(47, 68, 94)
    private val cyan = Color.rgb(28, 150, 145)
    private val ink = Color.rgb(27, 42, 65)
    private val muted = Color.rgb(105, 120, 143)
    private val pale = Color.rgb(244, 247, 252)
    private val green = cyan

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = navy
        window.navigationBarColor = navy
        window.decorView.systemUiVisibility = 0

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pale)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(dp(14), dp(12), dp(14), dp(16))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = rounded(intArrayOf(navy, Color.rgb(35, 53, 75)), 20)
        }
        hero.addView(text("BDV  •  ASISTENTE", 13f, Color.rgb(177, 216, 255), true))
        hero.addView(text("Compra de divisas", 27f, Color.WHITE, true).apply {
            setPadding(0, dp(7), 0, dp(5))
        })
        hero.addView(text("Prepara tu cálculo con la tasa BCV del día y el límite que indique el banco.", 14f, Color.rgb(224, 235, 250), false))
        content.addView(hero, fullWidth())

        content.addView(space(9))
        val rateCard = card()
        rateCard.addView(sectionTitle("TASA BCV DEL DÍA", "Actualización diaria"))
        bcvRate = EditText(this).apply {
            hint = "Esperando tasa de hoy…"
            inputType = 8194
            textSize = 20f
            setTextColor(ink)
            setHintTextColor(Color.LTGRAY)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(intArrayOf(Color.rgb(246, 249, 253), Color.rgb(246, 249, 253)), 14, Color.rgb(225, 232, 242))
        }
        rateCard.addView(bcvRate, fullWidth())
        rateStatus = text("Consultando la tasa vigente…", 12f, muted, false).apply {
            setPadding(0, dp(9), 0, dp(4))
        }
        rateCard.addView(rateStatus)
        rateCard.addView(actionButton("Actualizar tasa", navy) { fetchBcvRate() }, fullWidth())
        content.addView(rateCard, fullWidth())

        content.addView(space(8))
        val amountCard = card()
        amountCard.addView(sectionTitle("TU MONTO OBJETIVO", "Sin límite fijo en la app"))
        amount = EditText(this).apply {
            hint = "Ejemplo: 500"
            inputType = 8194
            setText("500")
            textSize = 20f
            setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(intArrayOf(Color.rgb(246, 249, 253), Color.rgb(246, 249, 253)), 14, Color.rgb(225, 232, 242))
        }
        amountCard.addView(amount, fullWidth())
        limitStatus = text("Límite BDV pendiente: abre la pantalla de compra para detectar el monto máximo visible.", 13f, muted, false).apply {
            setPadding(0, dp(7), 0, dp(5))
        }
        amountCard.addView(limitStatus)
        content.addView(amountCard, fullWidth())

        content.addView(space(14))
        val totalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(intArrayOf(Color.WHITE, Color.WHITE), 20, Color.rgb(226, 234, 244))
        }
        totalCard.addView(text("ESTIMACIÓN EN BOLÍVARES", 12f, muted, true))
        result = text("Actualiza la tasa de hoy y calcula tu monto.", 19f, ink, true).apply {
            setPadding(0, dp(6), 0, dp(7))
        }
        totalCard.addView(result)
        totalCard.addView(text("Incluye el recargo configurado de 0,5 %. El importe final lo determina BDV.", 12f, muted, false))
        content.addView(totalCard, fullWidth())
        content.addView(space(14))
        val quickActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val updateLimitButton = actionButton("Actualizar límite", navy) {
            readDetectedLimit()
            calculateTotal()
        }
        calculateButton = actionButton("Calcular total", navy) {
            readDetectedLimit()
            calculateTotal()
        }
        quickActions.addView(updateLimitButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            marginEnd = dp(6)
        })
        quickActions.addView(calculateButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(quickActions, fullWidth())
        content.addView(space(7))
        content.addView(actionButton("START  ·  ABRIR BANCO DE VENEZUELA", cyan) {
            val configuredUsd = parseAmount(amount.text.toString())
            if (configuredUsd != null && configuredUsd > 0) {
                getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                    .putString("target_usd", amount.text.toString().trim())
                    .apply()
            }
            if (!rateVerifiedToday) {
                result.text = "Primero actualiza y verifica la tasa correspondiente a hoy."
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
        }, fullWidth())
        content.addView(space(16))
        val note = text(
            "USO SEGURO  ·  La app observa etiquetas visibles no editables. No lee claves, PIN, OTP ni datos biométricos; tampoco pulsa confirmar ni ejecuta compras. La huella y la confirmación permanecen bajo tu control. La tasa se consulta a través de BCV Today, un servicio independiente y no una API oficial del BCV.",
            12f, muted, false
        )
        note.setPadding(dp(3), dp(2), dp(3), dp(4))
        content.addView(note, fullWidth())

        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page)
        readDetectedLimit()
        fetchBcvRate()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(13), dp(14), dp(13))
        background = rounded(intArrayOf(Color.WHITE, Color.WHITE), 20, Color.rgb(226, 234, 244))
    }

    private fun sectionTitle(title: String, subtitle: String): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(7))
        }
        wrap.addView(text(title, 12f, blue, true))
        wrap.addView(text(subtitle, 13f, muted, false).apply { setPadding(0, dp(3), 0, 0) })
        return wrap
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun actionButton(label: String, color: Int, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = rounded(intArrayOf(color, color), 14)
        stateListAnimator = null
        minHeight = dp(42)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        setOnClickListener { action() }
    }

    private fun rounded(colors: IntArray, radius: Int, stroke: Int? = null) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR, colors
    ).apply {
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun space(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun fullWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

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
            "Límite BDV pendiente: abre la pantalla de compra para detectar el monto máximo visible."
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

    private fun parseRateDate(value: String): LocalDate? {
        val datePart = value.trim().take(10)
        return try {
            LocalDate.parse(datePart, DateTimeFormatter.ISO_LOCAL_DATE)
        } catch (_: Exception) {
            try {
                LocalDate.parse(value.trim(), DateTimeFormatter.ofPattern("dd/MM/yyyy"))
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun fetchBcvRate() {
        rateVerifiedToday = false
        rateStatus.text = "Consultando tasa publicada para hoy…"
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
                val candidate = json.optDouble("USD").takeIf { it.isFinite() && it > 0 }
                date = json.optString("effective_date", json.optString("date", "sin fecha"))
                val effectiveDate = parseRateDate(date)
                val today = LocalDate.now(ZoneId.of("America/Caracas"))
                if (candidate == null) throw IllegalStateException("La respuesta no contiene una tasa USD válida.")
                if (effectiveDate == null || effectiveDate != today) {
                    throw IllegalStateException("La fuente no publicó una tasa con fecha de hoy ($today). Fecha recibida: $date.")
                }
                rate = candidate
            } catch (e: Exception) {
                error = e.message ?: "No se pudo consultar la tasa."
            } finally {
                connection?.disconnect()
            }
            runOnUiThread {
                if (rate != null) {
                    bcvRate.setText(rate.toString())
                    rateVerifiedToday = true
                    rateStatus.text = "✓ Tasa verificada para hoy · $date · BCV Today"
                    rateStatus.setTextColor(green)
                    calculateTotal()
                } else {
                    bcvRate.setText("")
                    rateVerifiedToday = false
                    rateStatus.text = "Tasa no válida para hoy: $error"
                    rateStatus.setTextColor(Color.rgb(183, 75, 52))
                    result.text = "No calculamos con una tasa de otro día. Intenta actualizar más tarde."
                }
            }
        }.start()
    }

    private fun calculateTotal() {
        val requested = parseAmount(amount.text.toString())
        val rate = parseAmount(bcvRate.text.toString())
        if (!rateVerifiedToday || requested == null || rate == null || requested <= 0 || rate <= 0) {
            result.text = "Actualiza primero la tasa BCV correspondiente a hoy y revisa el monto."
            return
        }
        val effective = detectedLimitUsd?.let { minOf(requested, it) } ?: requested
        val warning = if (detectedLimitUsd == null) {
            "\nLímite BDV aún no detectado; se muestra tu objetivo sin validar el límite."
        } else {
            "\nMonto considerado: ${fmt.format(effective)} USD."
        }
        result.text = "Bs. ${fmt.format(effective * rate * 1.005)}\nTotal estimado con 0,5 % adicional.$warning"
    }

    private fun isObserverEnabled(): Boolean {
        val expected = ComponentName(this, BdvAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}
