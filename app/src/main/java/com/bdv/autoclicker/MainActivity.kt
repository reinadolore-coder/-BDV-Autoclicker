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
    private lateinit var totalCompra: TextView
    private lateinit var totalEquivalente: TextView
    private lateinit var totalComision: TextView
    private lateinit var totalSaldo: TextView
    private lateinit var rateStatus: TextView
    private lateinit var limitStatus: TextView
    private lateinit var automationStatus: TextView
    private lateinit var balancesStatus: TextView
    private var botLogView: TextView? = null
    private val logRefreshTask = object : Runnable {
        override fun run() {
            refreshBotLog()
            if (::balancesStatus.isInitialized && ::bcvRate.isInitialized) refreshBalanceSummary()
            rateHandler.postDelayed(this, 1000L)
        }
    }
    private lateinit var accountCardView: View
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
        // Limpiar el monto solo al abrir la app desde cero, no al recrear
        // MainActivity por rotación o por una recreación del sistema.
        if (savedInstanceState == null) {
            // Cada apertura en frío de BDV Asistente inicia una sesión bancaria nueva.
            // No reutilizar saldos ni límites guardados de una cuenta anterior.
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .remove("target_usd")
                .remove("visible_balance_ves")
                .remove("visible_balance_usd")
                .remove("visible_balance_updated_at")
                .remove("limit_text")
                .remove("limit_usd")
                .remove("origin_account_match")
                .remove("destination_account_match")
                .putBoolean("bdv_logged_in", false)
                .putBoolean("origin_account_selected", false)
                .putBoolean("destination_account_selected", false)
                .apply()
        }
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
            setPadding(dp(11), dp(6), dp(11), dp(6))
            background = rounded(intArrayOf(Color.rgb(5, 72, 176), Color.rgb(0, 119, 238)), 22)
            elevation = dp(3).toFloat()
        }
        val brand = android.text.SpannableString("◆ ◆ ◆  BDV  •  ASISTENTE")
        brand.setSpan(android.text.style.ForegroundColorSpan(Color.rgb(255, 196, 35)), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        brand.setSpan(android.text.style.ForegroundColorSpan(Color.rgb(20, 125, 220)), 2, 3, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        brand.setSpan(android.text.style.ForegroundColorSpan(Color.rgb(220, 45, 65)), 4, 5, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        hero.addView(TextView(this).apply {
            text = brand
            textSize = 13f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        hero.addView(text("Compra de divisas", 19f, Color.WHITE, true).apply {
            setPadding(0, dp(2), 0, 0)
        })
        hero.addView(text("Configura monto, cuentas y datos.", 12f, Color.rgb(205, 226, 255), true))
        content.addView(hero, fullWidth())

        content.addView(space(3))
        val topCards = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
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
        rateCard.addView(actionButton("Actualizar tasa", cyan) { fetchBcvRate() }.apply {
            textSize = 14f
            minHeight = dp(38)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }, fullWidth())
        topCards.addView(rateCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topCards.addView(space(6).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })

        val amountCard = card()
        amountCard.addView(sectionTitle("MONTO A COMPRAR · USD", "Se enviará el monto indicado, sujeto a saldo y límite BDV.", green))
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
            minHeight = dp(40)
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
        amount.setText("")
        amount.hint = "Escribe el monto que deseas comprar en USD"
        amountCard.addView(amount, fullWidth())
        commissionCheckBox = CheckBox(this).apply {
            text = "Incluir comisión del 0,5 %"
            textSize = 12f
            setTextColor(Color.WHITE)
            isChecked = getSharedPreferences("bdv_state", MODE_PRIVATE)
                .getBoolean("commission_enabled", true)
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
        topCards.addView(amountCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(topCards, fullWidth())

        // Saldos y datos del formulario comparten una fila compacta.
        content.addView(space(5))
        val middleCards = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val accountCard = card()
        accountCardView = accountCard
        accountCard.visibility = View.GONE
        accountCard.addView(sectionTitle("SALDOS Y DISPONIBILIDAD", "Importes leídos directamente de BDV", green))
        balancesStatus = text(
            "Bolívares: esperando lectura de BDV…\nDólares: esperando lectura de BDV…\nDisponibilidad: esperando saldos y tasa vigente.",
            12f, muted, false
        ).apply { setPadding(dp(2), dp(5), dp(2), dp(2)) }
        accountCard.addView(balancesStatus, fullWidth())
        accountCard.addView(actionButton("Limpiar saldos", amber) {
            clearBalances()
        }, fullWidth())
        middleCards.addView(accountCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        
        // Dos listas preconfiguradas que corresponden exactamente a los campos
        // del formulario grande de BDV. Se eligen aquí una sola vez y el servicio
        // usa estos valores guardados al llegar a cada desplegable.
        val formChoiceCard = card()
        formChoiceCard.addView(sectionTitle("DATOS DEL FORMULARIO", "Se aplicarán después de la huella.", green))
        fun choiceRow(title: String, key: String, options: List<String>) {
            val accountPrefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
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
                            isSingleLine = false
                            maxLines = 4
                            ellipsize = null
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
            "Selecciona una opción",
            "Materia prima",
            "Sueldos y Salarios",
            "Pago de Proveedores",
            "Cancelación de préstamos",
            "Ahorro",
            "Inventario",
            "Pago de Servicios",
            "Honorarios Profesionales",
            "Posición propia del Banco",
            "Capital de trabajo",
            "Mobiliario y equipos",
            "Otros"
        ))
        choiceRow("Actividades económicas", "economic_activity", listOf(
            "Selecciona una opción",
            "Agricultura, Silvicultura y pesca",
            "Explotación de minas y canteras",
            "Industrias Manufactureras",
            "Suministro de electricidad, gas, vapor y aire acondicionado",
            "Suministro de agua; alcantarillado, gestión de desechos y actividades de saneamiento",
            "Construcción",
            "Comercio al por mayor y al por menor; reparación de los vehículos de motor y de las motocicletas",
            "Transporte y almacenamiento",
            "Alojamiento y servicios de comida",
            "Información y comunicación",
            "Actividades financieras y de seguros",
            "Actividades inmobiliarias",
            "Actividades profesionales, científicas y técnicas",
            "Actividades administrativas y servicios de apoyo",
            "Administración pública y defensa; planes de seguridad social de afiliación obligatoria",
            "Enseñanza",
            "Servicios sociales y relacionados con la Salud humana",
            "Artes, entretenimiento y recreación",
            "Otras actividades de servicio",
            "Actividades de los hogares en calidad de empleadores, actividades indiferenciadas de producción de bienes y servicios de los hogares para uso propio",
            "Actividades de organizaciones y órganos extraterritoriales",
            "No aplica (Únicamente para clientes Personas Naturales)"
        ))
        middleCards.addView(formChoiceCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(middleCards, fullWidth())
        content.addView(space(4))
        val totalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(intArrayOf(Color.rgb(5, 29, 68), Color.rgb(7, 35, 79)), 18, Color.rgb(20, 112, 205))
        }
        totalCard.addView(text("TOTAL ESTIMADO", 14f, Color.rgb(255, 197, 25), true))
        totalCard.addView(text("Importe estimado en bolívares.", 11f, muted, true))
        fun totalLine(label: String, color: Int): TextView {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(2), 0, dp(2))
            }
            val pill = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                background = rounded(intArrayOf(color, color), 18)
                setPadding(dp(10), dp(2), dp(10), dp(2))
            }
            val value = text("→  —", 16f, Color.WHITE, true).apply { setPadding(dp(12), 0, 0, 0) }
            line.addView(pill, LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT))
            line.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            totalCard.addView(line, fullWidth())
            return value
        }
        totalCompra = totalLine("Compra:", Color.rgb(0, 190, 94))
        totalEquivalente = totalLine("Equivalente:", Color.rgb(0, 166, 230))
        totalComision = totalLine("Comisión 0,5%:", Color.rgb(245, 126, 0))
        totalSaldo = totalLine("Saldo requerido:", Color.rgb(220, 170, 0))
        result = text("Actualiza la tasa y escribe el monto.", 13f, muted, false).apply {
            setPadding(0, dp(3), 0, 0)
        }
        totalCard.addView(result)
        content.addView(totalCard, fullWidth())
        // El total y la capacidad se recalculan automáticamente al actualizar
        // la tasa o cambiar el monto. No hacen falta botones manuales duplicados.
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
            } else if (!BdvAccessibilityService.isRunning) {
                // El permiso aparece activado, pero Android detuvo el servicio
                // (por ejemplo, después de "Forzar detención"). Sin servicio no
                // aparecen START ni el registro sobre BDV.
                prefs.edit().putBoolean("start_pending_accessibility", true)
                    .putBoolean("automation_active", false).apply()
                result.text = "⚠️ El bot está apagado. En Accesibilidad, apaga y vuelve a encender BDV Autoclicker, y regresa a esta app."
                AlertDialog.Builder(this)
                    .setTitle("El bot no está activo")
                    .setMessage(
                        "Android detuvo el bot (por ejemplo, al cerrar o detener la app).\n\n" +
                        "1. Toca «Abrir Accesibilidad».\n" +
                        "2. Entra en BDV Autoclicker.\n" +
                        "3. Apágalo y vuelve a encenderlo.\n" +
                        "4. Regresa a esta app: BDV se abrirá solo con START y el registro."
                    )
                    .setPositiveButton("Abrir Accesibilidad") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            } else {
                prefs.edit().putBoolean("start_pending_accessibility", false)
                    .putBoolean("automation_active", false).apply()
                launchBdv()
            }
        }
        automationStatus = text("●  Estado del bot: esperando START.", 14f, Color.rgb(255, 205, 35), true).apply {
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(intArrayOf(Color.rgb(5, 29, 68), Color.rgb(5, 29, 68)), 14, Color.rgb(20, 112, 205))
        }

        content.addView(space(4))
        val logCard = card()
        logCard.addView(sectionTitle("REGISTRO DEL BOT", "Cada pantalla y acción, la más reciente arriba. Si se queda quieto, aquí ves dónde.", green))
        val logText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.rgb(255, 235, 150))
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(intArrayOf(Color.rgb(2, 12, 30), Color.rgb(2, 12, 30)), 10)
            text = "Sin acciones registradas."
        }
        botLogView = logText
        logCard.addView(logText, fullWidth())
        val logButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        logButtons.addView(actionButton("Compartir registro", cyan) {
            val all = BotLog.lines(getSharedPreferences("bdv_state", MODE_PRIVATE)).joinToString("\n")
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, if (all.isBlank()) "Registro vacío." else all)
            }
            startActivity(Intent.createChooser(send, "Compartir registro del bot"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logButtons.addView(space(6).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
        logButtons.addView(actionButton("Borrar registro", amber) {
            BotLog.clear(getSharedPreferences("bdv_state", MODE_PRIVATE))
            refreshBotLog()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logCard.addView(logButtons, fullWidth())
        content.addView(logCard, fullWidth())
        content.addView(space(4))
        val note = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = rounded(intArrayOf(Color.rgb(5, 29, 68), Color.rgb(5, 29, 68)), 12, Color.rgb(20, 112, 205))
        }
        note.addView(text("🛡  USO SEGURO", 12f, Color.rgb(255, 197, 25), true))
        note.addView(text(
            "La app observa etiquetas visibles no editables. No lee claves, PIN, OTP ni datos biométricos. La huella la colocas tú; el bot completa las pantallas y toca Continuar y Confirmar. La tasa se consulta a través de BCV Today, un servicio independiente y no una API oficial del BCV.",
            10f, Color.rgb(255, 220, 130), false
        ))
        content.addView(note, fullWidth())

        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(6))
            fitsSystemWindows = true
            background = rounded(intArrayOf(Color.rgb(5, 24, 56), Color.rgb(5, 24, 56)), 0, Color.rgb(20, 112, 205))
        }
        bottomBar.addView(automationStatus, fullWidth())
        startButton.apply {
            textSize = 18f
            letterSpacing = 0.04f
            minHeight = dp(52)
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
        setPadding(dp(10), dp(7), dp(10), dp(7))
        background = rounded(intArrayOf(Color.rgb(5, 29, 68), Color.rgb(7, 35, 79)), 18, Color.rgb(20, 112, 205))
    }

    private fun sectionTitle(title: String, subtitle: String, subtitleColor: Int = Color.rgb(190, 215, 247)): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(2))
        }
        wrap.addView(text(title, 14f, Color.rgb(255, 197, 25), true))
        wrap.addView(text(subtitle, 11f, subtitleColor, true).apply { setPadding(0, dp(1), 0, 0) })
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
        minHeight = dp(36)
        elevation = dp(1).toFloat()
        setPadding(dp(7), dp(2), dp(7), dp(2))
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

    private fun refreshBotLog() {
        val view = botLogView ?: return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val lines = BotLog.lines(prefs)
        view.text = if (lines.isEmpty()) "Sin acciones registradas." else lines.takeLast(40).reversed().joinToString("\n")
        if (::automationStatus.isInitialized) {
            val status = prefs.getString("last_service_status", null)
            automationStatus.text = status?.let { "Estado del bot: $it" } ?: "Estado del bot: sin actividad registrada."
        }
    }

    override fun onPause() {
        rateHandler.removeCallbacks(logRefreshTask)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        rateHandler.removeCallbacks(logRefreshTask)
        rateHandler.post(logRefreshTask)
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
            if (prefs.getBoolean("start_pending_accessibility", false) &&
                isObserverEnabled() && BdvAccessibilityService.isRunning) {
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
            .remove("origin_account_match")
            .remove("destination_account_match")
            .putLong("session_token", getSharedPreferences("bdv_state", MODE_PRIVATE).getLong("session_token", 0L) + 1L)
            .putBoolean("probe_submitted", false)
            .putBoolean("automation_active", true)
            .putBoolean("origin_account_selected", false)
            .putBoolean("destination_account_selected", false)
            .putBoolean("limit_retry_pending", false)
            .putBoolean("limit_back_sent", false)
            .putBoolean("final_amount_submitted", false)
            .putBoolean("final_continue_sent", false)
            .remove("visible_balance_ves")
            .remove("visible_balance_usd")
            .remove("visible_balance_updated_at")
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
    
    private fun clearBalances() {
        getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
            .remove("visible_balance_ves")
            .remove("visible_balance_usd")
            .remove("visible_balance_updated_at")
            .putBoolean("bdv_logged_in", false)
            .apply()
        BotLog.add(getSharedPreferences("bdv_state", MODE_PRIVATE), "Saldos borrados con el botón Limpiar saldos.")
        if (::balancesStatus.isInitialized) refreshBalanceSummary()
        if (::result.isInitialized && ::amount.isInitialized && ::bcvRate.isInitialized) calculateTotal()
    }

    private fun refreshBalanceSummary() {
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val loggedIn = prefs.getBoolean("bdv_logged_in", false)
        val vesLabel = prefs.getString("visible_balance_ves", null)
        val usdLabel = prefs.getString("visible_balance_usd", null)
        if (!loggedIn) {
            // No mostrar datos residuales de una cuenta cerrada o no abierta.
            balancesStatus.text =
                "No hay una cuenta BDV abierta en esta sesión.\nDisponibilidad para comprar: 0,00 USD"
            accountCardView.visibility = View.VISIBLE
            return
        }
        val rate = parseAmount(bcvRate.text.toString())
        val updatedAt = prefs.getLong("visible_balance_updated_at", 0L)
        val freshness = if (updatedAt > 0L) {
            "Lectura: " + java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                .format(java.util.Date(updatedAt)) + "."
        } else ""
        val raw = vesLabel?.let {
            Regex("""([0-9][0-9.,]*)""").find(it)?.groupValues?.get(1)
        }
        val balance = raw?.let { parseAmount(it) }
        val feeFactor = if (::commissionCheckBox.isInitialized && commissionCheckBox.isChecked) 1.005 else 1.0
        val usdCapacity = if (balance != null && balance >= 0 && rate != null && rate > 0)
            balance / (rate * feeFactor) else null
        val bankLimit = prefs.getString("limit_usd", null)?.toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0 }
        val capacity = usdCapacity?.let { minOf(it, bankLimit ?: it) }
        balancesStatus.text = buildString {
            if (!vesLabel.isNullOrBlank()) append("Saldo Cuenta Corriente: ").append(vesLabel).append("\n")
            if (!usdLabel.isNullOrBlank()) append("Saldo Cuenta USD: ").append(usdLabel).append("\n")
            append("Disponibilidad para comprar: ")
            if (capacity != null) {
                append(fmt.format(capacity)).append(" USD")
                if (bankLimit != null && usdCapacity != null && bankLimit < usdCapacity)
                    append(" (límite máximo indicado por BDV)")
            } else {
                append("pendiente de lectura del saldo en bolívares")
            }
            if (freshness.isNotBlank()) append("\n").append(freshness)
        }
        // Mantener visible el bloque de saldos incluso mientras BDV termina de exponerlos.
        // Así el usuario ve el estado real de lectura y no una sección que desaparece.
        accountCardView.visibility = View.VISIBLE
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
        val commissionEnabled = if (::commissionCheckBox.isInitialized) commissionCheckBox.isChecked else true
        val baseVes = requested * rate
        val feeVes = if (commissionEnabled) baseVes * 0.005 else 0.0
        val totalVes = baseVes + feeVes
        val warning = when {
            detectedLimitUsd == null -> "\nLímite BDV aún no detectado; se validará al entrar en Compra."
            requested > detectedLimitUsd!! -> "\nEl monto supera el máximo vigente de BDV (${fmt.format(detectedLimitUsd!!)} USD); no se enviará."
            else -> "\nMonto dentro del límite detectado de BDV."
        }
        totalCompra.text = "→  ${fmt.format(requested)} USD"
        totalEquivalente.text = "→  Bs. ${fmt.format(baseVes)}"
        totalComision.text = "→  Bs. ${fmt.format(feeVes)}"
        (totalComision.parent as? View)?.visibility = if (commissionEnabled) View.VISIBLE else View.GONE
        totalSaldo.text = "→  Bs. ${fmt.format(totalVes)}"
        val vesLabel = getSharedPreferences("bdv_state", MODE_PRIVATE).getString("visible_balance_ves", null)
        val balance = vesLabel?.let { Regex("""([0-9][0-9.,]*)""").find(it)?.groupValues?.get(1) }?.let { parseAmount(it) }
        val enough = when {
            balance == null -> "\nSaldo en bolívares aún no leído: abre Inicio en BDV para saber si alcanza."
            balance >= totalVes -> "\n✅ Tu saldo de Bs. ${fmt.format(balance)} alcanza para ${fmt.format(requested)} USD" +
                (if (commissionEnabled) " con la comisión del 0,5 %." else ".")
            else -> "\n❌ Tu saldo de Bs. ${fmt.format(balance)} no alcanza: faltan Bs. ${fmt.format(totalVes - balance)}" +
                (if (commissionEnabled) " (incluye la comisión del 0,5 %)." else ".")
        }
        result.text = (warning.trim() + enough).trim()
    }

    private fun isObserverEnabled(): Boolean {
        val expected = ComponentName(this, BdvAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }
}
