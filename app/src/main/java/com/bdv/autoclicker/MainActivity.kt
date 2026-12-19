package com.bdv.autoclicker

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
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
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var amount: EditText
    private lateinit var commissionCheckBox: CheckBox
    private lateinit var bcvRate: EditText
    private lateinit var result: TextView
    private lateinit var rateStatus: TextView
    private lateinit var limitStatus: TextView
    private lateinit var automationStatus: TextView
    private lateinit var balancesStatus: TextView
    private lateinit var calculateButton: Button
    private var detectedLimitUsd: Double? = null
    private var rateVerifiedToday = false
    private val caracasZone = ZoneId.of("America/Caracas")
    private val rateHandler = Handler(Looper.getMainLooper())
    private val rateRefreshTask = object : Runnable {
        override fun run() {
            if (::rateStatus.isInitialized) fetchBcvRate()
            rateHandler.postDelayed(this, 15 * 60 * 1000L)
        }
    }
    private val fmt = DecimalFormat("#,##0.00", DecimalFormatSymbols(Locale.US))
    private val rateEndpoint = "https://bcv.today/api/v1/rate.json"

    private val navy = Color.rgb(6, 20, 44)       // #06142C
    private val blue = Color.rgb(10, 61, 143)      // #0A3D8F
    private val cyan = Color.rgb(14, 99, 201)      // #0E63C9
    private val ink = Color.WHITE
    private val muted = Color.rgb(190, 207, 231)
    private val pale = Color.rgb(6, 20, 44)        // #06142C
    private val cardBlue = Color.rgb(11, 34, 74)   // #0B224A
    private val fieldBlue = Color.rgb(7, 27, 59)
    private val fieldText = Color.WHITE
    private val green = Color.rgb(118, 220, 164)
    private val amber = Color.rgb(184, 115, 20)    // #B87314

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = navy
        window.navigationBarColor = navy
        window.decorView.systemUiVisibility = 0

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pale)
            fitsSystemWindows = true
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            setPadding(dp(10), dp(6), dp(10), dp(14))
            fitsSystemWindows = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(intArrayOf(Color.rgb(10, 61, 143), Color.rgb(14, 99, 201)), 18)
        }
        hero.addView(text("BDV  •  ASISTENTE", 12f, Color.WHITE, true))
        hero.addView(text("Compra de divisas", 18f, Color.WHITE, true).apply {
            setPadding(0, dp(2), 0, dp(1))
        })
        hero.addView(text("Configura monto, cuentas y datos.", 11f, Color.WHITE, false))
        content.addView(hero, fullWidth())

        content.addView(space(3))
        val topCards = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }
        val rateCard = card()
        rateCard.addView(sectionTitle("TASA BCV DEL DÍA", "Actualización diaria"))
        bcvRate = EditText(this).apply {
            hint = "Esperando tasa de hoy…"
            inputType = 8194
            textSize = 12f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, Color.rgb(46, 95, 163))
        }
        rateCard.addView(bcvRate, fullWidth())
        rateStatus = text("Consultando la tasa vigente…", 12f, muted, false).apply {
            setPadding(0, dp(5), 0, dp(2))
        }
        rateCard.addView(rateStatus)
        rateCard.addView(actionButton("Actualizar tasa", amber) { fetchBcvRate() }, fullWidth())
        topCards.addView(rateCard, fullWidth())
        topCards.addView(space(8))

        val amountCard = card()
        amountCard.addView(sectionTitle("MONTO A COMPRAR · USD", "Se enviará este mismo monto, sujeto a saldo y límite BDV."))
        amount = EditText(this).apply {
            hint = "Ejemplo: 300 USD"
            inputType = 8194
            textSize = 16f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, Color.rgb(46, 95, 163))
            minHeight = dp(46)
        }
        amount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val configured = parseAmount(s?.toString().orEmpty())
                val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                if (configured != null && configured > 0) {
                    prefs.edit().putString("target_usd", s.toString().trim()).apply()
                } else {
                    // Never leave an old amount armed after the user clears or
                    // temporarily invalidates the target field.
                    prefs.edit().remove("target_usd").apply()
                }
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        amount.setText(getSharedPreferences("bdv_state", MODE_PRIVATE).getString("target_usd", "").orEmpty())
        amountCard.addView(amount, fullWidth())
        commissionCheckBox = CheckBox(this).apply {
            text = "Incluir comisión del 0,5 %"
            textSize = 12f
            setTextColor(Color.WHITE)
            isChecked = getSharedPreferences("bdv_state", MODE_PRIVATE)
                .getBoolean("commission_enabled", false)
            setOnCheckedChangeListener { _, checked ->
                getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                    .putBoolean("commission_enabled", checked).apply()
                if (::result.isInitialized && ::bcvRate.isInitialized) calculateTotal()
            }
        }
        amountCard.addView(commissionCheckBox, fullWidth())
        limitStatus = text("Límite BDV pendiente: abre la pantalla de compra para detectar el monto máximo visible.", 13f, muted, false).apply {
            setPadding(0, dp(4), 0, dp(2))
        }
        amountCard.addView(limitStatus)
        topCards.addView(amountCard, fullWidth())
        content.addView(topCards, fullWidth())

        // Optional account matchers let the user choose among multiple BDV
        // accounts without embedding account numbers in the application.
        content.addView(space(5))
        val accountCard = card()
        accountCard.addView(sectionTitle("TUS CUENTAS BDV", "Cuentas que seleccionará el asistente"))
        val accountPrefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (accountPrefs.getString("origin_account_match", null).isNullOrBlank()) accountPrefs.edit().putString("origin_account_match", "Saldo Cuenta Corriente (01020097)").apply()
        if (accountPrefs.getString("destination_account_match", null).isNullOrBlank()) accountPrefs.edit().putString("destination_account_match", "Saldo Cuenta USD (01021605)").apply()
        val originAccount = EditText(this).apply {
            hint = "Saldo Cuenta Corriente (01020097)"
            setSingleLine(true)
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            textSize = 13f
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, Color.rgb(46, 95, 163))
            minHeight = dp(44)
            setText(accountPrefs.getString("origin_account_match", "Saldo Cuenta Corriente (01020097)").orEmpty().ifBlank { "Saldo Cuenta Corriente (01020097)" })
        }
        originAccount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                accountPrefs.edit().putString("origin_account_match", s?.toString()?.trim().orEmpty()).apply()
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        accountCard.addView(originAccount, fullWidth())
        val destinationAccount = EditText(this).apply {
            hint = "Saldo Cuenta USD (01021605)"
            setSingleLine(true)
            textSize = 13f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, Color.rgb(46, 95, 163))
            setText(accountPrefs.getString("destination_account_match", "Saldo Cuenta USD (01021605)").orEmpty().ifBlank { "Saldo Cuenta USD (01021605)" })
        }
        destinationAccount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                accountPrefs.edit().putString("destination_account_match", s?.toString()?.trim().orEmpty()).apply()
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        accountCard.addView(destinationAccount, fullWidth())
        content.addView(accountCard, fullWidth())
        content.addView(space(8))

        // Dos listas preconfiguradas que corresponden exactamente a los campos
        // del formulario grande de BDV. Se eligen aquí una sola vez y el servicio
        // usa estos valores guardados al llegar a cada desplegable.
        val formChoiceCard = card()
        formChoiceCard.addView(sectionTitle("DATOS DEL FORMULARIO", "Se aplicarán después de las huellas."))
        fun choiceRow(title: String, key: String, options: List<String>) {
            formChoiceCard.addView(text(title, 12f, Color.WHITE, true))
            val spinner = android.widget.Spinner(this).apply {
                adapter = object : android.widget.ArrayAdapter<String>(
                    this@MainActivity,
                    android.R.layout.simple_spinner_item,
                    options
                ) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        return (super.getView(position, convertView, parent) as TextView).apply {
                            setTextColor(Color.WHITE)
                            textSize = 13f
                            setPadding(dp(10), dp(5), dp(10), dp(5))
                        }
                    }
                    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                        return (super.getDropDownView(position, convertView, parent) as TextView).apply {
                            setTextColor(Color.WHITE)
                            setBackgroundColor(fieldBlue)
                            textSize = 13f
                            setPadding(dp(12), dp(10), dp(12), dp(10))
                        }
                    }
                }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                val saved = accountPrefs.getString(key, "").orEmpty()
                val index = options.indexOfFirst { it.equals(saved, true) }
                setSelection(if (index >= 0) index else 0)
                background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, Color.rgb(46, 95, 163))
                setPadding(dp(8), dp(4), dp(8), dp(4))
                setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { }
                    override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                        val selected = options.getOrNull(position).orEmpty()
                        if (selected.isNotBlank() && selected != "Selecciona una opción") {
                            accountPrefs.edit().putString(key, selected).apply()
                        } else {
                            accountPrefs.edit().remove(key).apply()
                        }
                    }
                })
            }
            formChoiceCard.addView(spinner, fullWidth())
            formChoiceCard.addView(space(5))
        }
        choiceRow("Destino de los fondos", "funds_destination", listOf(
            "Selecciona una opción", "Honorarios Profesionales", "Pago de Servicios",
            "Ahorro", "Inventario", "Cancelación de préstamos"
        ))
        choiceRow("Actividades económicas", "economic_activity", listOf(
            "Selecciona una opción", "Alojamiento y servicios de comida",
            "Información y comunicación", "Actividades inmobiliarias",
            "Actividades financieras y de seguros", "Comercio al por mayor y al por menor"
        ))
        content.addView(formChoiceCard, fullWidth())
        content.addView(space(8))
        val balancesCard = card()
        balancesCard.addView(sectionTitle("SALDOS Y DISPONIBILIDAD", "Datos leídos de BDV; no se muestran importes inventados."))
        balancesStatus = text(
            "Saldos BDV: esperando los saldos disponibles de ambas cuentas…",
            12f, muted, false
        ).apply { setPadding(dp(5), dp(4), dp(5), dp(4)) }
        balancesCard.addView(balancesStatus, fullWidth())
        content.addView(balancesCard, fullWidth())

        content.addView(space(8))
        val totalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            background = rounded(intArrayOf(Color.rgb(11, 34, 74), Color.rgb(11, 34, 74)), 16, Color.rgb(184, 115, 20))
        }
        totalCard.addView(text("TOTAL ESTIMADO", 12f, Color.rgb(255, 190, 92), true))
        result = text("Actualiza la tasa y calcula el monto.", 16f, ink, true).apply {
            setPadding(0, dp(3), 0, dp(4))
        }
        totalCard.addView(result)
        totalCard.addView(text("Importe estimado en bolívares.", 10f, muted, false))
        content.addView(totalCard, fullWidth())
        content.addView(space(8))
        val quickActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val updateLimitButton = actionButton("Actualizar límite", blue) {
            readDetectedLimit()
            calculateTotal()
        }
        calculateButton = actionButton("Calcular total", blue) {
            readDetectedLimit()
            calculateTotal()
        }
        quickActions.addView(updateLimitButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginEnd = dp(6)
        })
        quickActions.addView(calculateButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            marginStart = dp(6)
        })
        content.addView(quickActions, fullWidth())
        content.addView(space(8))
        val startButton = actionButton("▶  INICIAR ASISTENTE BDV", cyan) {
            val configuredUsd = parseAmount(amount.text.toString())
            val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
            if (configuredUsd == null || configuredUsd <= 0) {
                result.text = "Escribe primero el monto exacto en USD que deseas comprar."
                amount.requestFocus()
                return@actionButton
            }
            if (configuredUsd > 500.0) {
                result.text = "El máximo permitido por BDV-Autoclicker es 500 USD. Reduce el monto para continuar."
                amount.requestFocus()
                return@actionButton
            }
            if (configuredUsd > 0) {
                prefs.edit().putString("target_usd", amount.text.toString().trim()).apply()
            } else {
                prefs.edit().remove("target_usd").apply()
            }
            if (!isObserverEnabled()) {
                prefs.edit().putBoolean("start_pending_accessibility", true)
                    .putBoolean("automation_active", false).apply()
                result.text = "Activa el servicio de accesibilidad BDV. Al regresar, START abrirá el banco automáticamente."
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                prefs.edit().putBoolean("start_pending_accessibility", false)
                    .putBoolean("automation_active", false).apply()
                launchBdv()
            }
        }
        automationStatus = text("Estado del bot: esperando START.", 12f, Color.rgb(255, 190, 92), true).apply {
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }

        content.addView(space(4))
        val note = text(
            "USO SEGURO  ·  La app observa etiquetas visibles no editables. No lee claves, PIN, OTP ni datos biométricos; tampoco pulsa confirmar ni ejecuta compras. La huella y la confirmación permanecen bajo tu control. La tasa se consulta a través de BCV Today, un servicio independiente y no una API oficial del BCV.",
            10f, muted, false
        )
        note.setPadding(dp(3), dp(2), dp(3), dp(4))
        content.addView(note, fullWidth())

        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(8))
            fitsSystemWindows = true
            background = rounded(intArrayOf(Color.rgb(11, 34, 74), Color.rgb(11, 34, 74)), 0, Color.rgb(46, 95, 163))
        }
        bottomBar.addView(automationStatus, fullWidth())
        startButton.apply {
            textSize = 14f
            letterSpacing = 0.04f
            minHeight = dp(54)
            elevation = dp(5).toFloat()
            background = rounded(
                intArrayOf(Color.rgb(14, 99, 201), Color.rgb(10, 61, 143)),
                16, Color.rgb(255, 190, 92)
            )
        }
        bottomBar.addView(startButton, fullWidth())
        page.addView(bottomBar, fullWidth())
        setContentView(page)
        readDetectedLimit()
        fetchBcvRate()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = rounded(intArrayOf(cardBlue, cardBlue), 14, Color.rgb(46, 95, 163))
    }

    private fun sectionTitle(title: String, subtitle: String): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        wrap.addView(text(title, 12f, Color.rgb(255, 190, 92), true))
        wrap.addView(text(subtitle, 10f, Color.rgb(174, 194, 222), false).apply { setPadding(0, dp(2), 0, 0) })
        return wrap
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size * 0.88f
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun actionButton(label: String, color: Int, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 11f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(Color.WHITE)
        val upper = when (color) {
            amber -> Color.rgb(214, 145, 39)
            cyan -> Color.rgb(14, 99, 201)
            else -> Color.rgb(24, 83, 165)
        }
        val lower = when (color) {
            amber -> Color.rgb(142, 82, 12)
            cyan -> Color.rgb(7, 48, 112)
            else -> Color.rgb(8, 40, 94)
        }
        background = rounded(intArrayOf(upper, lower), 14, Color.rgb(75, 125, 190))
        stateListAnimator = null
        minHeight = dp(44)
        elevation = dp(2).toFloat()
        setPadding(dp(10), dp(4), dp(10), dp(4))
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
            rateHandler.removeCallbacks(rateRefreshTask)
            rateHandler.postDelayed(rateRefreshTask, 15 * 60 * 1000L)
            readDetectedLimit()
            if (::balancesStatus.isInitialized) refreshBalanceSummary()
            if (::result.isInitialized && ::amount.isInitialized && ::bcvRate.isInitialized) calculateTotal()
            if (::automationStatus.isInitialized) {
                val status = getSharedPreferences("bdv_state", MODE_PRIVATE)
                    .getString("last_service_status", null)
                automationStatus.text = status?.let { "Estado del bot: $it" }
                    ?: "Estado del bot: sin actividad registrada."
            }
            val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
            if (prefs.getBoolean("start_pending_accessibility", false) && isObserverEnabled()) {
                prefs.edit().putBoolean("start_pending_accessibility", false)
                    .putBoolean("automation_active", true).apply()
                launchBdv()
            }
        }
    }

    private fun launchBdv() {
        // A previous BDV session's limit must never be presented as if it
        // belonged to the new purchase session. The service will repopulate
        // these values only after reading the current BDV screen.
        getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
            .remove("limit_text")
            .remove("limit_usd")
            .remove("visible_balance_ves")
            .remove("visible_balance_usd")
            .putLong("session_token", getSharedPreferences("bdv_state", MODE_PRIVATE).getLong("session_token", 0L) + 1L)
            .putBoolean("probe_submitted", false)
            .putBoolean("automation_active", true)
            .putBoolean("origin_account_selected", false)
            .putBoolean("destination_account_selected", false)
            .putBoolean("limit_retry_pending", false)
            .putBoolean("limit_back_sent", false)
            .putBoolean("final_amount_submitted", false)
            .apply()
        detectedLimitUsd = null
        readDetectedLimit()
        if (rateVerifiedToday) calculateTotal()
        else result.text = "START activo. Abriendo BDV; actualiza la tasa al regresar."
        val candidate = packageManager.getInstalledApplications(0)
            .asSequence()
            .filter { it.packageName != packageName }
            .map { app -> app to app.loadLabel(packageManager).toString() }
            .filter { (app, label) ->
                app.packageName.contains("bdv", true) ||
                    app.packageName.contains("venezuela", true) ||
                    label.contains("Banco de Venezuela", true)
            }
            .mapNotNull { (app, _) ->
                packageManager.getLaunchIntentForPackage(app.packageName)?.let { app.packageName to it }
            }
            .firstOrNull()
        if (candidate != null) {
            val (bdvPackage, launchIntent) = candidate
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putString("bdv_package", bdvPackage)
                .putString("last_service_status", "BDV identificado: $bdvPackage. Esperando la pantalla de Divisas.")
                .apply()
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        } else {
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putBoolean("automation_active", false).apply()
            result.text = "No pude localizar BDV automáticamente. Abre Banco de Venezuela desde su icono."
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
    
    private fun refreshBalanceSummary() {
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val vesLabel = prefs.getString("visible_balance_ves", null)
        val usdLabel = prefs.getString("visible_balance_usd", null)
        val rate = parseAmount(bcvRate.text.toString())
        if (vesLabel.isNullOrBlank()) {
            balancesStatus.text = "Saldo BDV pendiente de consultar. Abre BDV para leer el saldo real."
            return
        }
        val raw = Regex("""([0-9][0-9.,]*)""").find(vesLabel)?.groupValues?.get(1)
        val balance = raw?.let { parseAmount(it) }
        if (balance == null || balance < 0) {
            balancesStatus.text = "Saldo BDV leído: $vesLabel. No se pudo interpretar el importe."
            return
        }
        val usdCapacity = if (rate != null && rate > 0) balance / rate else null
        val bankLimit = prefs.getString("limit_usd", null)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 }
        val capacity = usdCapacity?.let { minOf(it, bankLimit ?: it) }
        val actualUsd = usdLabel?.let { "Saldo cuenta USD: $it." } ?: ""
        val updatedAt = prefs.getLong("visible_balance_updated_at", 0L)
        val freshness = if (updatedAt > 0L) {
            "Lectura: " + java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                .format(java.util.Date(updatedAt)) + "."
        } else "Lectura sin fecha registrada."
        balancesStatus.text = buildString {
            append("Saldo en bolívares: $vesLabel. ")
            if (actualUsd.isNotBlank()) append(actualUsd).append(" ")
            if (usdCapacity != null) {
                append("Equivalente aproximado: ${fmt.format(usdCapacity)} USD. ")
                append("Puedes comprar: ${fmt.format(capacity ?: 0.0)} USD")
                if (bankLimit != null && bankLimit < usdCapacity) append(" (limitado por el máximo BDV)")
                append(".")
            } else {
                append("Falta una tasa BCV válida de hoy para calcular tu capacidad en USD.")
            }
            append(" ").append(freshness)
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
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val now = ZonedDateTime.now(caracasZone)
        val today = now.toLocalDate()
        val afterSixPm = now.hour >= 18
        val targetDate = if (afterSixPm) today.plusDays(1) else today
        rateStatus.text = if (afterSixPm) {
            "Consultando la tasa BCV publicada para mañana…"
        } else {
            "Consultando la última tasa BCV vigente…"
        }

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
                    ?: throw IllegalStateException("Fecha de vigencia no reconocible: $date.")
                if (candidate == null) throw IllegalStateException("La respuesta no contiene una tasa USD válida.")
                val ageDays = java.time.temporal.ChronoUnit.DAYS.between(effectiveDate, today)

                when {
                    effectiveDate == targetDate && effectiveDate.isAfter(today) -> {
                        prefs.edit()
                            .putString("bcv_pending_rate", candidate.toString())
                            .putString("bcv_pending_date", date)
                            .apply()
                        val oldRate = prefs.getString("bcv_rate", null)?.toDoubleOrNull()
                        val oldDate = parseRateDate(prefs.getString("bcv_rate_date", "").orEmpty())
                        if (oldRate != null && oldRate > 0 && oldDate != null &&
                            !oldDate.isAfter(today) &&
                            java.time.temporal.ChronoUnit.DAYS.between(oldDate, today) in 0..3) {
                            rate = oldRate
                            date = prefs.getString("bcv_rate_date", date).orEmpty()
                        } else {
                            error = "La tasa para mañana ($date) está publicada; se activa a medianoche de Venezuela."
                        }
                    }
                    effectiveDate == today -> {
                        rate = candidate
                        prefs.edit().remove("bcv_pending_rate").remove("bcv_pending_date").apply()
                    }
                    !effectiveDate.isAfter(today) && ageDays in 0..3 -> {
                        rate = candidate
                    }
                    else -> throw IllegalStateException("Fecha de vigencia inesperada ($date).")
                }
            } catch (e: Exception) {
                error = e.message ?: "No se pudo consultar la tasa."
            } finally {
                connection?.disconnect()
            }

            runOnUiThread {
                if (rate != null) {
                    bcvRate.setText(rate.toString())
                    rateVerifiedToday = true
                    val effective = parseRateDate(date)
                    val currentDate = LocalDate.now(caracasZone)
                    prefs.edit()
                        .putString("bcv_rate", rate.toString())
                        .putString("bcv_rate_date", date)
                        .apply()
                    rateStatus.text = if (effective == currentDate) {
                        "✓ Tasa BCV vigente hoy · Fecha valor: $date · Fuente: BCV Today"
                    } else {
                        "✓ Última tasa oficial disponible · Fecha valor: $date · Se conserva hasta la próxima vigencia."
                    }
                    rateStatus.setTextColor(green)
                    calculateTotal()
                    if (::balancesStatus.isInitialized) refreshBalanceSummary()
                } else {
                    val cachedRate = prefs.getString("bcv_rate", null)?.toDoubleOrNull()
                    val cachedDate = prefs.getString("bcv_rate_date", "").orEmpty()
                    val cachedEffective = parseRateDate(cachedDate)
                    val currentDate = LocalDate.now(caracasZone)
                    val cachedAge = cachedEffective?.let {
                        java.time.temporal.ChronoUnit.DAYS.between(it, currentDate)
                    }
                    if (cachedRate != null && cachedRate > 0 && cachedAge != null && cachedAge in 0..3) {
                        bcvRate.setText(cachedRate.toString())
                        rateVerifiedToday = true
                        rateStatus.text = "✓ Se conserva la última tasa válida · Fecha valor: $cachedDate. Próxima consulta automática en 15 min."
                        rateStatus.setTextColor(green)
                        calculateTotal()
                    } else {
                        rateVerifiedToday = false
                        rateStatus.text = "No hay una tasa BCV vigente validada: $error"
                        rateStatus.setTextColor(Color.rgb(255, 190, 92))
                        result.text = "No calculamos hasta obtener una tasa BCV válida."
                    }
                    if (::balancesStatus.isInitialized) refreshBalanceSummary()
                }
            }
        }.start()
    }

    private fun calculateTotal() {
        val requested = parseAmount(amount.text.toString())
        val rate = parseAmount(bcvRate.text.toString())
        if (!rateVerifiedToday || requested == null || rate == null || requested <= 0 || rate <= 0) {
            result.text = "Actualiza la tasa BCV vigente y revisa el monto."
            return
        }
        if (requested > 500.0) {
            result.text = "El máximo permitido es 500 USD. El bot no enviará un monto superior."
            return
        }
        val commissionEnabled = getSharedPreferences("bdv_state", MODE_PRIVATE)
            .getBoolean("commission_enabled", false)
        val baseVes = requested * rate
        val feeVes = if (commissionEnabled) baseVes * 0.005 else 0.0
        val totalVes = baseVes + feeVes
        val warning = when {
            detectedLimitUsd == null -> "\nLímite BDV aún no detectado; se validará al entrar en Compra."
            requested > detectedLimitUsd!! -> "\nEl monto supera el máximo vigente de BDV (${fmt.format(detectedLimitUsd!!)} USD); no se enviará."
            else -> "\nMonto dentro del límite detectado de BDV."
        }
        result.text = buildString {
            append("Compra: ${fmt.format(requested)} USD\n")
            append("Equivalente: Bs. ${fmt.format(baseVes)}\n")
            if (commissionEnabled) append("Comisión 0,5 %: Bs. ${fmt.format(feeVes)}\n")
            append("Saldo requerido: Bs. ${fmt.format(totalVes)}")
            append(warning)
        }
    }

    private fun isObserverEnabled(): Boolean {
        val expected = ComponentName(this, BdvAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}
