package com.bdv.autoclicker

import android.app.Activity
import android.app.AlertDialog
import java.math.BigDecimal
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
    private companion object { const val MERCANTIL_LOGIN_URL = "https://www30.mercantilbanco.com/" }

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
    private var bdvSectionView: View? = null
    private var mercSectionView: View? = null
    private var startButtonView: Button? = null
    private var bankButtons: Pair<Button, Button>? = null
    private var statusDot: View? = null
    private var statusAction: Button? = null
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
    private var settingRateProgrammatically = false
    /** Calculadora de diferencia por aumento de tasa (solo pantalla; no toca el bot). */
    private var calcHoy: EditText? = null
    private var calcHoyManual = false
    private var calcMananaManual = false
    private var calcSyncing = false
    private var calcRecalc: (() -> Unit)? = null

    private fun setRateProgrammatically(value: String) {
        settingRateProgrammatically = true
        try { bcvRate.setText(value) } finally { settingRateProgrammatically = false }
        syncCalcHoy(value)
    }

    /** Precarga «Tasa hoy» con la tasa BCV mientras no se haya editado a mano. */
    private fun syncCalcHoy(value: String) {
        val f = calcHoy ?: return
        if (calcHoyManual || parseAmount(value)?.takeIf { it > 0 } == null) return
        calcSyncing = true
        try { f.setText(value) } finally { calcSyncing = false }
        calcRecalc?.invoke()
    }

    /** Certificado intermedio oficial de Sectigo que bcv.org.ve no envía (su cadena está
     *  incompleta y Android la rechaza). Solo se usa para conexiones a bcv.org.ve; el
     *  nombre del servidor se sigue verificando. Vence en 2036. */
    private val bcvIntermediatePem = """
-----BEGIN CERTIFICATE-----
MIIGTDCCBDSgAwIBAgIQLBo8dulD3d3/GRsxiQrtcTANBgkqhkiG9w0BAQwFADBf
MQswCQYDVQQGEwJHQjEYMBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTYwNAYDVQQD
Ey1TZWN0aWdvIFB1YmxpYyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gUm9vdCBSNDYw
HhcNMjEwMzIyMDAwMDAwWhcNMzYwMzIxMjM1OTU5WjBgMQswCQYDVQQGEwJHQjEY
MBYGA1UEChMPU2VjdGlnbyBMaW1pdGVkMTcwNQYDVQQDEy5TZWN0aWdvIFB1Ymxp
YyBTZXJ2ZXIgQXV0aGVudGljYXRpb24gQ0EgT1YgUjM2MIIBojANBgkqhkiG9w0B
AQEFAAOCAY8AMIIBigKCAYEApkMtJ3R06jo0fceI0M52B7K+TyMeGcv2BQ5AVc3j
lYt76TvHIu/nNe22W/RJXX9rWUD/2GE6GF5x0V4bsY7K3IeJ8E7+KzG/TGboySfD
u+F52jqQBbY62ofhYjMeiAbLI02+FqwHeM8uIrUtcX8b2RCxF358TB0NHVccAXZc
FYgZndZCeXxjuca7pJJ20LLUnXtgXcjAE1vY4WvbReW0W6mkeZyNGdmpTcFs5Y+s
yy6LtE5Zocji9J9NlNnReox2RWVyEXpA1ChZ4gqN+ZpVSIQ0HBorVFbBKyhdZyEX
gZgNSNtBRwxqwIzJePJhYd4ZUhO1vk+/uP3nwDk0p95q/j7naXNCSvESnrHPypaB
WRK066nKfPRPi9m9kIOhMdYfS8giFRTcdgL24Ycilj7ecAK9Trh0VbjwouJ4WH+x
bt47u68ZFCD/ac55I0DNHkCpaPruj6e9Rmr7K46wZDAYXuEAqB7tGG/jd6JAA+H2
O44CV98NRsU213f1kScIZntNAgMBAAGjggGBMIIBfTAfBgNVHSMEGDAWgBRWc1hk
lfmSGrASKgRieaFAFYghSTAdBgNVHQ4EFgQU42Z0u3BojSxdTg6mSo+bNyKcgpIw
DgYDVR0PAQH/BAQDAgGGMBIGA1UdEwEB/wQIMAYBAf8CAQAwHQYDVR0lBBYwFAYI
KwYBBQUHAwEGCCsGAQUFBwMCMBsGA1UdIAQUMBIwBgYEVR0gADAIBgZngQwBAgIw
VAYDVR0fBE0wSzBJoEegRYZDaHR0cDovL2NybC5zZWN0aWdvLmNvbS9TZWN0aWdv
UHVibGljU2VydmVyQXV0aGVudGljYXRpb25Sb290UjQ2LmNybDCBhAYIKwYBBQUH
AQEEeDB2ME8GCCsGAQUFBzAChkNodHRwOi8vY3J0LnNlY3RpZ28uY29tL1NlY3Rp
Z29QdWJsaWNTZXJ2ZXJBdXRoZW50aWNhdGlvblJvb3RSNDYucDdjMCMGCCsGAQUF
BzABhhdodHRwOi8vb2NzcC5zZWN0aWdvLmNvbTANBgkqhkiG9w0BAQwFAAOCAgEA
BZXWDHWC3cubb/e1I1kzi8lPFiK/ZUoH09ufmVOrc5ObYH/XKkWUexSPqRkwKFKr
7r8OuG+p7VNB8rifX6uopqKAgsvZtZsq7iAFw04To6vNcxeBt1Eush3cQ4b8nbQR
MQLChgEAqwhuXp9P48T4QEBSksYav7+aFjNySsLYlPzNqVM3RNwvBdvp6vgDtGwc
xlKQZVuuNVIaoYyls8swhxDeSHKpRdxRauTLZ+pl+wGvy0pnrLEJGSz9mOEmfbod
e/XopR2NGqaHJ6bIjyxPu6UtyQGI26En7UAEozACrHz06Nx2jTAY9E6NeB6XuobE
wLK025ZRmvglcURG1BrV24tGHHTgxCe8M3oGlpUSMTKQ2dkgljZVYt+gKdFtWELZ
MuRdi+X3XsrR8LFz+aLUiDRfQqhmw3RxjIyVKvvu9UPYY1nsvxYmFnUSeM+2q1z/
iPUry+xDY9MC6+IhleKT094VKdFVp7LXH42+wvU+17lRolQ2mK2N/nBLVBwaIhib
QXw4VYKwB86Bc6eS6iqsc94KEgD/U4VsjmgfhK+Xp4NM+VYzTTa3QeV3p8xOM0cw
q1p8oZFA+OBcz3FYWpDIe5j0NWKlw9hXsTyPY/HeZUV59akskSOSRSmDfe8wJDPX
58uB9/7lud0G3x0pxQAcffP0ayKavNwDTw4UfJ34cEw=
-----END CERTIFICATE-----
""".trimIndent()

    private fun bcvSslFactory(): javax.net.ssl.SSLSocketFactory {
        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
        val ca = cf.generateCertificate(bcvIntermediatePem.byteInputStream())
        val ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply {
            load(null, null); setCertificateEntry("sectigo_ov_r36", ca)
        }
        val tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        return javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
    }

    /** Lee bcv.org.ve: tasa USD publicada y su «Fecha Valor». */
    private fun fetchBcvOrgVe(): Pair<Double, LocalDate> {
        val cn = (URL("https://www.bcv.org.ve/").openConnection() as javax.net.ssl.HttpsURLConnection).apply {
            connectTimeout = 12000; readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android) BDV-Autoclicker")
            setRequestProperty("Cache-Control", "no-cache")
        }
        // Primero con la confianza normal de Android; si la cadena incompleta falla,
        // se reintenta añadiendo el intermedio oficial de Sectigo.
        val html = try {
            try {
                if (cn.responseCode != HttpURLConnection.HTTP_OK) throw IllegalStateException("HTTP ${cn.responseCode}")
                cn.inputStream.bufferedReader().use { it.readText() }
            } finally { cn.disconnect() }
        } catch (e: javax.net.ssl.SSLException) {
            val cn2 = (URL("https://www.bcv.org.ve/").openConnection() as javax.net.ssl.HttpsURLConnection).apply {
                sslSocketFactory = bcvSslFactory()
                connectTimeout = 12000; readTimeout = 20000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) BDV-Autoclicker")
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                if (cn2.responseCode != HttpURLConnection.HTTP_OK) throw IllegalStateException("HTTP ${cn2.responseCode}")
                cn2.inputStream.bufferedReader().use { it.readText() }
            } finally { cn2.disconnect() }
        }
        val block = html.substringAfter("id=\"dolar\"", "").take(1500)
        val raw = Regex("""<strong[^>]*>\s*([0-9.,]+)\s*</strong>""").find(block)?.groupValues?.get(1)
            ?: throw IllegalStateException("no encontré la tasa USD en bcv.org.ve")
        val rate = raw.replace(".", "").replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
            ?: throw IllegalStateException("tasa ilegible ($raw)")
        val fv = Regex("""Fecha Valor:\s*<span[^>]*content="(\d{4}-\d{2}-\d{2})""").find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("no encontré la Fecha Valor en bcv.org.ve")
        return rate to LocalDate.parse(fv)
    }

    /** Pone un valor del BCV en un campo de la calculadora sin marcarlo como editado a mano. */
    private fun setCalcField(f: EditText, key: String, v: Double) {
        val s = BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
        calcSyncing = true
        try { f.setText(s) } finally { calcSyncing = false }
        getSharedPreferences("bdv_state", MODE_PRIVATE).edit().putString(key, s).apply()
    }

    /** Link «Cargar tasas del BCV»: bcv.org.ve según la Fecha Valor (lunes a viernes).
     *  Fecha valor posterior a hoy → Tasa mañana; hoy o anterior → Tasa hoy. La que falte se
     *  completa con el historial de BCV Today. Nunca sobrescribe un campo editado a mano. */
    private fun loadCalcRates(hoy: EditText, manana: EditText, st: TextView) {
        st.text = "Consultando bcv.org.ve…"
        st.setTextColor(muted)
        Thread {
            var hoyRate: Pair<Double, LocalDate>? = null
            var mananaRate: Pair<Double, LocalDate>? = null
            var fuente = "bcv.org.ve"
            var error: String? = null
            fun habil(d: LocalDate) = d.dayOfWeek != java.time.DayOfWeek.SATURDAY && d.dayOfWeek != java.time.DayOfWeek.SUNDAY
            val today = LocalDate.now(caracasZone)
            try {
                val (v, d) = fetchBcvOrgVe()
                if (d.isAfter(today)) mananaRate = v to d else hoyRate = v to d
            } catch (e: Exception) { error = e.message ?: "sin conexión"; fuente = "BCV Today (bcv.org.ve no respondió)" }
            if (hoyRate == null || (mananaRate == null && error != null)) {
                try {
                    val cn = (URL("https://bcv.today/api/v1/history.json").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10000; readTimeout = 15000; setRequestProperty("Accept", "application/json")
                    }
                    val body = try { cn.inputStream.bufferedReader().use { it.readText() } } finally { cn.disconnect() }
                    val arr = org.json.JSONArray(body)
                    val pts = sortedMapOf<LocalDate, Double>()
                    for (k in maxOf(0, arr.length() - 40) until arr.length()) {
                        val o = arr.getJSONObject(k)
                        val d = parseRateDate(o.optString("effective_date", o.optString("date", ""))) ?: continue
                        val v = o.optDouble("USD").takeIf { it.isFinite() && it > 0 } ?: continue
                        if (habil(d)) pts[d] = v
                    }
                    if (hoyRate == null) hoyRate = pts.filterKeys { !it.isAfter(today) }.entries.lastOrNull()?.let { it.value to it.key }
                    if (mananaRate == null) mananaRate = pts.filterKeys { it.isAfter(today) }.entries.firstOrNull()?.let { it.value to it.key }
                    if (error != null && (hoyRate != null || mananaRate != null)) error = null
                } catch (_: Exception) { }
            }
            runOnUiThread {
                val df = DateTimeFormatter.ofPattern("dd/MM")
                if (error != null && hoyRate == null && mananaRate == null) {
                    st.text = "No se pudo consultar el BCV ($error). Escribe las tasas a mano."
                    st.setTextColor(Color.rgb(255, 190, 92))
                    return@runOnUiThread
                }
                val partes = mutableListOf<String>()
                hoyRate?.let {
                    if (calcHoyManual) partes.add("Hoy BCV: ${fmt.format(it.first)} (valor ${it.second.format(df)}) — conservé tu valor a mano")
                    else { setCalcField(hoy, "calc_hoy", it.first); partes.add("Hoy: ${fmt.format(it.first)} (valor ${it.second.format(df)})") }
                }
                if (mananaRate != null) {
                    val m = mananaRate!!
                    if (calcMananaManual) partes.add("Mañana BCV: ${fmt.format(m.first)} (valor ${m.second.format(df)}) — conservé tu valor a mano")
                    else { setCalcField(manana, "calc_manana", m.first); partes.add("Mañana: ${fmt.format(m.first)} (valor ${m.second.format(df)})") }
                } else partes.add("Mañana: el BCV aún no la publica (suele salir en la tarde); escríbela a mano")
                st.text = "✓ " + partes.joinToString(" · ") + "\nFuente: $fuente. Para usar la del BCV en un campo editado, bórralo y toca el link."
                st.setTextColor(if (mananaRate != null) green else Color.rgb(255, 190, 92))
                calcRecalc?.invoke()
            }
        }.start()
    }

    private fun buildDiffCalculator(): View {
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val c = card()
        c.addView(sectionTitle("🧮 DIFERENCIA POR AUMENTO DE TASA", ""))
        fun field(hintText: String, key: String, initial: String = ""): EditText = EditText(this).apply {
            hint = hintText
            inputType = 8194
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            setSingleLine(true)
            isEnabled = true; isFocusable = true; isFocusableInTouchMode = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
            setText(prefs.getString(key, null) ?: initial)
        }
        fun row(l1: String, f1: EditText, l2: String, f2: EditText): View = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            fun col(l: String, f: EditText) = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(l, 12f, muted, true).apply { setPadding(0, dp(6), 0, dp(3)) })
                addView(f, fullWidth())
            }
            addView(col(l1, f1), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) })
            addView(col(l2, f2), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        }
        val cupo = field("Ej: 500", "calc_cupo")
        val comprado = field("Ej: 250", "calc_comprado")
        val bcvNow = parseAmount(if (::bcvRate.isInitialized) bcvRate.text.toString() else "")
            ?: prefs.getString("bcv_rate", null)?.toDoubleOrNull()
        calcHoyManual = prefs.getBoolean("calc_hoy_manual", false)
        calcMananaManual = prefs.getBoolean("calc_manana_manual", false)
        val hoy = field("Tasa hoy", "calc_hoy", bcvNow?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: "")
        calcHoy = hoy
        val manana = field("Tasa mañana", "calc_manana")
        c.addView(row("Cupo objetivo (USD)", cupo, "Ya comprado hoy (USD)", comprado))
        c.addView(row("Tasa hoy (Bs)", hoy, "Tasa mañana (Bs)", manana))
        val tasasStatus = text("", 12f, muted, false).apply { setPadding(0, dp(2), 0, dp(2)) }
        val tasasLink = text("🔗 Cargar tasas del BCV (lunes a viernes)", 13f, cyan, true).apply {
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setPadding(0, dp(8), 0, dp(2))
            setOnClickListener { loadCalcRates(hoy, manana, tasasStatus) }
        }
        c.addView(tasasLink)
        c.addView(tasasStatus)
        val conComision = CheckBox(this).apply {
            text = "Incluir comisión del 0,5 %"
            textSize = 13f
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("calc_comision_v2", true)
        }
        c.addView(conComision, fullWidth())
        val out = text("", 14f, Color.WHITE, false).apply { setPadding(0, dp(4), 0, dp(4)) }
        c.addView(out)
        var faltante = 0.0
        val recalc = {
            val cu = parseAmount(cupo.text.toString()) ?: 0.0
            val co = parseAmount(comprado.text.toString()) ?: 0.0
            faltante = maxOf(0.0, cu - co)
            val th = parseAmount(hoy.text.toString())
            val tm = parseAmount(manana.text.toString())
            // 29-dic AF: resultado simple. Ej.: cupo 500, comprado 250 →
            // "Para mañana debes tener: Bs. X" = faltante × tasa mañana + 0,5 %.
            val sb = StringBuilder("Te faltan ${fmt.format(faltante)} USD por comprar.")
            if (faltante <= 0.0) {
                sb.append("\nYa completaste el cupo: no necesitas más bolívares.")
            } else if (tm != null && tm > 0) {
                val base = faltante * tm
                val com = if (conComision.isChecked) base * 0.005 else 0.0
                val total = base + com
                sb.append("\n\n💰 PARA MAÑANA DEBES TENER: Bs. ${fmt.format(total)}")
                sb.append("\n\nCómo se calcula:")
                if (th != null && th > 0) {
                    val aHoy = faltante * th
                    val subida = base - aHoy
                    sb.append("\n• ${fmt.format(faltante)} USD a la tasa de hoy (${fmt.format(th)}): Bs. ${fmt.format(aHoy)}")
                    sb.append(if (subida >= 0) "\n• + Subida del dólar (${fmt.format(th)} → ${fmt.format(tm)}): Bs. ${fmt.format(subida)}"
                              else "\n• − Bajada del dólar (${fmt.format(th)} → ${fmt.format(tm)}): Bs. ${fmt.format(-subida)}")
                } else {
                    sb.append("\n• ${fmt.format(faltante)} USD × tasa mañana ${fmt.format(tm)}: Bs. ${fmt.format(base)}")
                }
                if (conComision.isChecked) sb.append("\n• + Comisión 0,5 %: Bs. ${fmt.format(com)}")
                else sb.append("\n• Sin comisión (marca la casilla para sumar el 0,5 %)")
                sb.append("\n= Total: Bs. ${fmt.format(total)}")
            } else sb.append("\nEscribe o carga la tasa de mañana para calcular cuántos Bs necesitas.")
            out.text = sb.toString()
        }
        calcRecalc = recalc
        fun watch(f: EditText, key: String, onEdit: (String) -> Unit = {}) = f.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { }
            override fun afterTextChanged(s: Editable?) {
                if (calcSyncing) return
                val v = s?.toString().orEmpty().trim()
                onEdit(v)
                prefs.edit().putString(key, v).apply()
                recalc()
            }
        })
        watch(cupo, "calc_cupo"); watch(comprado, "calc_comprado")
        // Edición a mano: queda fija hasta que la persona borre el campo.
        watch(hoy, "calc_hoy") { v ->
            calcHoyManual = v.isNotEmpty()
            prefs.edit().putBoolean("calc_hoy_manual", calcHoyManual).apply()
        }
        watch(manana, "calc_manana") { v ->
            calcMananaManual = v.isNotEmpty()
            prefs.edit().putBoolean("calc_manana_manual", calcMananaManual).apply()
        }
        conComision.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("calc_comision_v2", checked).apply()
            recalc()
        }
        c.addView(actionButton("⤴  Usar faltante", cyan) {
            if (faltante > 0) amount.setText(BigDecimal.valueOf(faltante).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString())
        }, fullWidth())
        recalc()
        return c
    }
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

    // Paleta: fondo oscuro neutro, tarjetas lisas, un solo azul de acción.
    // Paleta "noche bancaria": azul muy oscuro, tarjetas azul pizarra,
    // verde esmeralda para la acción principal y celeste para acciones secundarias.
    private val navy = Color.rgb(8, 17, 36)        // #081124 fondo
    private val surface = Color.rgb(16, 30, 58)    // #101E3A tarjetas
    private val line = Color.rgb(38, 64, 110)      // #26406E bordes
    private val primary = Color.rgb(16, 185, 129)  // #10B981 acción principal
    private val primaryDark = Color.rgb(5, 150, 105) // #059669
    private val blue = Color.rgb(10, 61, 143)      // #0A3D8F
    private val cyan = Color.rgb(56, 189, 248)     // #38BDF8 acciones secundarias
    private val coral = Color.rgb(248, 113, 113)   // #F87171 borrar/limpiar
    private val bdvRed = Color.rgb(215, 25, 32)    // #D71920
    private val mercBlue = Color.rgb(0, 82, 180)   // #0052B4
    private val ink = Color.WHITE
    private val muted = Color.rgb(190, 207, 231)
    private val pale = navy
    private val cardBlue = surface
    private val fieldBlue = Color.rgb(7, 27, 59)
    private val fieldText = Color.WHITE
    private val green = Color.rgb(118, 220, 164)
    private val amber = coral

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Limpiar el monto solo al abrir la app desde cero, no al recrear
        // MainActivity por rotación o por una recreación del sistema.
        if (savedInstanceState == null) {
            // Cada apertura en frío de BDV Asistente inicia una sesión bancaria nueva.
            // No reutilizar saldos ni límites guardados de una cuenta anterior.
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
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
            setPadding(dp(14), dp(12), dp(14), dp(20))
            fitsSystemWindows = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(intArrayOf(Color.rgb(12, 40, 92), Color.rgb(9, 94, 120)), 18, line)
        }
        hero.addView(text("💱  Compra de divisas", 20f, Color.WHITE, true))
        content.addView(hero, fullWidth())

        content.addView(space(8))
        content.addView(buildBankSelector(), fullWidth())
        content.addView(space(8))
        val bdvSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bdvSectionView = bdvSection
        val topCards = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }
        val rateCard = card()
        rateCard.addView(sectionTitle("📈 TASA BCV DEL DÍA", ""))
        bcvRate = EditText(this).apply {
            hint = "Tasa de hoy"
            inputType = 8194
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
        }
        rateCard.addView(bcvRate, fullWidth())
        bcvRate.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (settingRateProgrammatically || !::rateStatus.isInitialized) return
                val manual = parseAmount(s?.toString().orEmpty())?.takeIf { it > 0 }
                if (manual == null) {
                    rateVerifiedToday = false
                    if (::result.isInitialized) result.text = "Escribe una tasa válida (por ejemplo 298,14)."
                    return
                }
                rateVerifiedToday = true
                getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                    .putString("bcv_rate", manual.toString())
                    .putString("bot_rate", manual.toString())
                    .apply()
                syncCalcHoy(s?.toString().orEmpty())
                rateStatus.text = "✎ Tasa editada a mano: se usará para el cálculo y el bot."
                rateStatus.setTextColor(Color.rgb(255, 190, 92))
                if (::result.isInitialized && ::amount.isInitialized) calculateTotal()
            }
        })
        rateStatus = text("Consultando…", 12f, muted, false).apply {
            setPadding(0, dp(5), 0, dp(2))
        }
        rateCard.addView(rateStatus)
        rateCard.addView(actionButton("⟳  Actualizar tasa", cyan) { fetchBcvRate() }, fullWidth())
        topCards.addView(rateCard, fullWidth())
        topCards.addView(space(8))

        val amountCard = card()
        amountCard.addView(sectionTitle("💵 MONTO A COMPRAR · USD", ""))
        amount = EditText(this).apply {
            hint = "Ejemplo: 300 USD"
            inputType = 8194
            textSize = 15f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(190, 205, 220))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
            minHeight = dp(42)
        }
        amount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val configured = parseAmount(s?.toString().orEmpty())
                val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                if (configured != null && configured > 0) {
                    prefs.edit().putString("target_usd", configured.toString()).apply()
                } else {
                    // Never leave an old amount armed after the user clears or
                    // temporarily invalidates the target field.
                    prefs.edit().remove("target_usd").apply()
                }
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        val savedTarget = getSharedPreferences("bdv_state", MODE_PRIVATE).getString("target_usd", null)
            ?.let { parseAmount(it) }?.takeIf { it > 0 }
        amount.setText(savedTarget?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: "")
        amount.hint = "Ej: 100"
        amountCard.addView(amount, fullWidth())
        commissionCheckBox = CheckBox(this).apply {
            text = "Incluir comisión del 0,5 %"
            textSize = 13f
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
        limitStatus = text("Máximo BDV: —", 12f, muted, false).apply {
            setPadding(0, dp(4), 0, dp(2))
        }
        amountCard.addView(limitStatus)
        topCards.addView(amountCard, fullWidth())
        topCards.addView(space(8))
        topCards.addView(buildDiffCalculator(), fullWidth())
        topCards.addView(space(8))
        bdvSection.addView(topCards, fullWidth())

        // Saldos y datos del formulario comparten una fila compacta.
        bdvSection.addView(space(6))
        val middleCards = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
        }
        val accountCard = card()
        accountCardView = accountCard
        accountCard.visibility = View.GONE
        accountCard.addView(sectionTitle("🏦 SALDOS", ""))
        balancesStatus = text(
            "Bs: —\nUSD: —",
            13f, muted, false
        ).apply { setPadding(dp(2), dp(5), dp(2), dp(8)) }
        accountCard.addView(balancesStatus, fullWidth())
        accountCard.addView(actionButton("Limpiar", amber) {
            clearBalances()
        }, fullWidth())
        middleCards.addView(accountCard, fullWidth())
        
        // Dos listas preconfiguradas que corresponden exactamente a los campos
        // del formulario grande de BDV. Se eligen aquí una sola vez y el servicio
        // usa estos valores guardados al llegar a cada desplegable.
        val formChoiceCard = card()
        formChoiceCard.addView(sectionTitle("📝 DATOS DEL FORMULARIO", ""))
        fun choiceRow(title: String, key: String, options: List<String>) {
            val accountPrefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
            formChoiceCard.addView(text(title, 12f, muted, true).apply { setPadding(0, dp(4), 0, dp(3)) })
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
                background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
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
        // Sin campos de cuenta: el bot trabaja con cualquier cuenta BDV.
        getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
            .remove("bdv_ves_suffix").remove("bdv_usd_suffix").apply()
        topCards.addView(formChoiceCard, fullWidth())
        bdvSection.addView(middleCards, fullWidth())
        bdvSection.addView(space(6))
        val totalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(intArrayOf(surface, surface), 16, line)
        }
        totalCard.addView(text("🧮 TOTAL EN Bs", 13f, Color.WHITE, true).apply { setPadding(0, 0, 0, dp(6)) })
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
        totalComision = totalLine("Comisión:", Color.rgb(245, 126, 0))
        totalSaldo = totalLine("Necesitas:", Color.rgb(220, 170, 0))
        result = text("", 12f, muted, false).apply {
            setPadding(0, dp(3), 0, 0)
        }
        totalCard.addView(result)
        bdvSection.addView(totalCard, fullWidth())
        content.addView(bdvSection, fullWidth())
        val mercSection = buildMercantilSection()
        mercSectionView = mercSection
        content.addView(mercSection, fullWidth())
        // El total y la capacidad se recalculan automáticamente al actualizar
        // la tasa o cambiar el monto. No hacen falta botones manuales duplicados.
        content.addView(space(10))
        val startButton = actionButton("▶  INICIAR ASISTENTE BDV", cyan) {
            if (isMercantilSelected()) {
                startMercantil()
                return@actionButton
            }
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
                result.text = "⚠️ Bot apagado: reactívalo en Accesibilidad."
                showBotInactiveDialog()
            } else {
                prefs.edit().putBoolean("start_pending_accessibility", false)
                    .putBoolean("automation_active", false).apply()
                launchBdv()
            }
        }
        // Barra de estado: punto de color (solo lectura) + texto + botón real
        // Pausar / Reanudar / Activar según el estado verdadero del bot.
        automationStatus = text("Bot en pausa", 13f, Color.WHITE, true).apply {
            // Texto completo, sin "…": la barra crece en alto lo que haga falta.
            maxLines = Int.MAX_VALUE
            ellipsize = null
            setSingleLine(false)
            setHorizontallyScrolling(false)
            setPadding(dp(10), 0, dp(8), 0)
        }
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
            background = rounded(intArrayOf(navy, navy), 14, line)
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.GRAY) }
        }
        statusDot = dot
        statusRow.addView(dot, LinearLayout.LayoutParams(dp(12), dp(12)))
        statusRow.addView(automationStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val action = actionButton("Reanudar", cyan) { onStatusAction() }.apply {
            textSize = 13f
            minHeight = dp(36); minimumHeight = dp(36)
            minWidth = dp(96); minimumWidth = dp(96)
            setPadding(dp(12), 0, dp(12), 0)
        }
        statusAction = action
        statusRow.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))

        content.addView(space(10))
        val logCard = card()
        logCard.addView(sectionTitle("📋 REGISTRO DEL BOT", ""))
        val logText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.rgb(203, 213, 225))
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 10, line)
            text = "Sin acciones registradas."
        }
        botLogView = logText
        logCard.addView(logText, fullWidth())
        val logButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        logButtons.addView(actionButton("Compartir", cyan) {
            val all = BotLog.lines(getSharedPreferences("bdv_state", MODE_PRIVATE)).joinToString("\n")
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, if (all.isBlank()) "Registro vacío." else all)
            }
            startActivity(Intent.createChooser(send, "Compartir registro del bot"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logButtons.addView(space(6).apply { layoutParams = LinearLayout.LayoutParams(dp(6), 1) })
        logButtons.addView(actionButton("Borrar", amber) {
            BotLog.clear(getSharedPreferences("bdv_state", MODE_PRIVATE))
            refreshBotLog()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logCard.addView(logButtons, fullWidth())
        content.addView(logCard, fullWidth())

        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(10))
            fitsSystemWindows = true
            background = rounded(intArrayOf(surface, surface), 0)
        }
        bottomBar.addView(statusRow, fullWidth())
        bottomBar.addView(space(8))
        startButton.apply {
            textSize = 17f
            letterSpacing = 0.05f
            minHeight = dp(56)
            elevation = dp(6).toFloat()
            setTextColor(Color.WHITE)
            background = ripple(rounded(intArrayOf(primary, primaryDark), 16, Color.rgb(110, 231, 183)))
        }
        bottomBar.addView(startButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        startButtonView = startButton
        page.addView(bottomBar, fullWidth())
        setContentView(page)
        applyBankMode()
        updateStatusBar()
        readDetectedLimit()
        fetchBcvRate()
    }

    // ---------------- Selector de banco y módulo Mercantil ----------------

    private fun prefs() = getSharedPreferences("bdv_state", MODE_PRIVATE)

    private fun isMercantilSelected() = MercantilBot.isMercantilMode(prefs())

    private fun buildBankSelector(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(intArrayOf(surface, surface), 16, line)
        }
        fun tab(label: String, mode: String) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            val logo = if (mode == "mercantil") BankLogos.mercantil(dp(26)) else BankLogos.bdv(dp(26))
            setCompoundDrawablesRelative(logo, null, null, null)
            compoundDrawablePadding = dp(8)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            stateListAnimator = null
            minHeight = dp(44)
            setOnClickListener {
                if (prefs().getString(MercantilBot.MODE_KEY, "bdv") != mode) {
                    prefs().edit()
                        .putString(MercantilBot.MODE_KEY, mode)
                        .putBoolean("automation_active", false)
                        .putString("last_service_status", if (mode == "mercantil") "Banco seleccionado: Mercantil (web)." else "Banco seleccionado: Banco de Venezuela.")
                        .apply()
                }
                applyBankMode()
            }
        }
        val bdv = tab("Banco de Venezuela", "bdv")
        val merc = tab("Mercantil", "mercantil")
        row.addView(bdv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(space(4).apply { layoutParams = LinearLayout.LayoutParams(dp(4), 1) })
        row.addView(merc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bankButtons = bdv to merc
        return row
    }

    private fun applyBankMode() {
        val merc = isMercantilSelected()
        bdvSectionView?.visibility = if (merc) View.GONE else View.VISIBLE
        mercSectionView?.visibility = if (merc) View.VISIBLE else View.GONE
        startButtonView?.text = if (merc) "▶  INICIAR MERCANTIL" else "▶  INICIAR ASISTENTE BDV"
        bankButtons?.let { (bdv, m) ->
            fun style(b: Button, on: Boolean, brand: Int) {
                b.setTextColor(if (on) Color.WHITE else muted)
                b.alpha = if (on) 1f else 0.75f
                b.background = ripple(
                    if (on) rounded(intArrayOf(brand, blend(brand, Color.BLACK, 0.35f)), 12, blend(brand, Color.WHITE, 0.35f))
                    else rounded(intArrayOf(surface, surface), 12)
                )
            }
            style(bdv, !merc, bdvRed); style(m, merc, mercBlue)
        }
    }

    private fun styledField(hintText: String, value: String, type: Int): EditText = EditText(this).apply {
        hint = hintText
        inputType = type
        textSize = 16f
        setText(value)
        setTextColor(Color.WHITE)
        setHintTextColor(Color.rgb(120, 136, 160))
        setSingleLine(true)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
    }

    private fun fieldLabel(value: String) = text(value, 13f, muted, true).apply {
        setPadding(0, dp(10), 0, dp(4))
    }

    private fun optionSpinner(options: List<String>, key: String): android.widget.Spinner {
        val all = listOf("Selecciona una opción") + options
        return android.widget.Spinner(this).apply {
            adapter = object : android.widget.ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, all) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getView(position, convertView, parent) as TextView).apply {
                        setTextColor(Color.WHITE); textSize = 15f; setPadding(dp(12), dp(8), dp(12), dp(8))
                    }
                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getDropDownView(position, convertView, parent) as TextView).apply {
                        setTextColor(Color.WHITE); setBackgroundColor(fieldBlue); textSize = 15f
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                    }
            }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            val saved = prefs().getString(key, "").orEmpty()
            val idx = all.indexOfFirst { it.equals(saved, true) }
            setSelection(if (idx >= 0) idx else 0)
            background = rounded(intArrayOf(fieldBlue, fieldBlue), 12, line)
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { }
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position > 0) prefs().edit().putString(key, all[position]).apply()
                    else prefs().edit().remove(key).apply()
                }
            }
        }
    }

    private fun buildMercantilSection(): View {
        val section = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val p = prefs()

        val compra = card()
        compra.addView(sectionTitle("COMPRA EN MERCANTIL", "Por la web en Chrome, con datos móviles.", green))
        compra.addView(fieldLabel("Monto a comprar (USD)"))
        val montoField = styledField("Ejemplo: 100", p.getString(MercantilBot.K_AMOUNT, "").orEmpty(), 8194)
        montoField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                prefs().edit().putString(MercantilBot.K_AMOUNT, s?.toString()?.trim().orEmpty()).apply()
            }
            override fun afterTextChanged(s: Editable?) { }
        })
        compra.addView(montoField, fullWidth())

        compra.addView(fieldLabel("Cuenta destino en dólares"))
        val group = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.VERTICAL }
        fun radio(label: String, acct: String) = android.widget.RadioButton(this).apply {
            id = View.generateViewId()
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            tag = acct
        }
        val r1 = radio("Intervención ••3126", MercantilBot.INTERVENCION_ACCOUNT)
        val r2 = radio("Cash ••0639  (máx. 20 USD por día)", MercantilBot.CASH_ACCOUNT)
        group.addView(r1); group.addView(r2)
        val savedAcct = p.getString(MercantilBot.K_ACCOUNT, MercantilBot.INTERVENCION_ACCOUNT)
        group.check(if (savedAcct == MercantilBot.CASH_ACCOUNT) r2.id else r1.id)
        if (p.getString(MercantilBot.K_ACCOUNT, null) == null)
            p.edit().putString(MercantilBot.K_ACCOUNT, MercantilBot.INTERVENCION_ACCOUNT).apply()
        group.setOnCheckedChangeListener { g, checkedId ->
            val acct = g.findViewById<View>(checkedId)?.tag?.toString() ?: return@setOnCheckedChangeListener
            prefs().edit().putString(MercantilBot.K_ACCOUNT, acct).apply()
        }
        compra.addView(group, fullWidth())
        section.addView(compra, fullWidth())
        section.addView(space(10))

        val datos = card()
        datos.addView(sectionTitle("DATOS DEL FORMULARIO", "El bot los elige solo en el paso 2.", green))
        datos.addView(fieldLabel("Origen de los fondos"))
        datos.addView(optionSpinner(MercantilBot.ORIGENES, MercantilBot.K_ORIGEN), fullWidth())
        datos.addView(fieldLabel("Motivo de la compra"))
        datos.addView(optionSpinner(MercantilBot.MOTIVOS, MercantilBot.K_MOTIVO), fullWidth())
        section.addView(datos, fullWidth())
        section.addView(space(10))

        val hora = card()
        hora.addView(sectionTitle("HORA DE DISPARO", "El bot deja listo el paso 1 y toca Continuar a esta hora exacta.", green))
        val usarHora = CheckBox(this).apply {
            text = "Esperar la hora exacta"
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = !p.getString(MercantilBot.K_HORA, "08:30:00").isNullOrBlank()
        }
        val horaField = styledField("08:30:00", p.getString(MercantilBot.K_HORA, null)?.takeIf { it.isNotBlank() } ?: "08:30:00", android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_TIME)
        fun saveHora() {
            prefs().edit().putString(MercantilBot.K_HORA, if (usarHora.isChecked) horaField.text.toString().trim() else "").apply()
            horaField.isEnabled = usarHora.isChecked
            horaField.alpha = if (usarHora.isChecked) 1f else 0.45f
        }
        usarHora.setOnCheckedChangeListener { _, _ -> saveHora() }
        horaField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { saveHora() }
            override fun afterTextChanged(s: Editable?) { }
        })
        saveHora()
        hora.addView(usarHora, fullWidth())
        hora.addView(horaField, fullWidth())
        hora.addView(text("Formato 24 h: 08:30:00. Si a esa hora no abre, el bot sigue intentando hasta que lo pauses. Activa Fecha y hora automática en Ajustes.", 12f, muted, false).apply {
            setPadding(0, dp(8), 0, 0)
        })
        section.addView(hora, fullWidth())
        section.addView(space(10))

        val pasos = card()
        pasos.addView(sectionTitle("CÓMO USARLO", "Tú solo miras; no hay huella en Mercantil.", green))
        pasos.addView(text(
            "1. Llena monto, cuenta, origen, motivo y hora.\n" +
            "2. Toca INICIAR MERCANTIL: se abre Chrome.\n" +
            "3. Escribe usuario y clave en Mercantil y toca START.\n" +
            "4. El bot va a Compra de divisas, deja listo el paso 1 y a la hora exacta hace los 4 pasos.\n" +
            "5. Si sale \"Algo ha salido mal\", toca Regresar y repite. Se detiene con \"compra fue exitosa\".",
            14f, Color.WHITE, false
        ))
        section.addView(pasos, fullWidth())
        return section
    }

    private fun startMercantil() {
        val p = prefs()
        val monto = MercantilBot.parseEs(p.getString(MercantilBot.K_AMOUNT, "").orEmpty())
        val msg = when {
            monto == null || monto <= 0 -> "Escribe el monto en USD para Mercantil."
            p.getString(MercantilBot.K_ORIGEN, "").isNullOrBlank() -> "Elige el Origen de los fondos."
            p.getString(MercantilBot.K_MOTIVO, "").isNullOrBlank() -> "Elige el Motivo de la compra."
            !p.getString(MercantilBot.K_HORA, "").isNullOrBlank() && MercantilBot.triggerMillis(p.getString(MercantilBot.K_HORA, "")) == null ->
                "La hora debe tener el formato 08:30:00."
            else -> null
        }
        if (msg != null) {
            android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        p.edit().putBoolean("automation_active", false)
            .putString("last_service_status", "Mercantil listo. Inicia sesión en Chrome y toca START.").apply()
        if (!isObserverEnabled()) {
            android.widget.Toast.makeText(this, "Activa el servicio de accesibilidad del bot y vuelve a tocar INICIAR.", android.widget.Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        // Abre directamente Mercantil en Línea Personas en Chrome (pantalla de usuario y clave).
        // Tú escribes usuario y clave; el bot no los toca. Luego tocas START.
        val url = android.net.Uri.parse(MERCANTIL_LOGIN_URL)
        val enChrome = Intent(Intent.ACTION_VIEW, url).apply {
            setPackage("com.android.chrome")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("com.android.browser.application_id", "com.android.chrome")
        }
        try {
            startActivity(enChrome)
            android.widget.Toast.makeText(this, "Abriendo Mercantil. Escribe tu usuario y clave, y toca START.", android.widget.Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
                android.widget.Toast.makeText(this, "No pude abrir Mercantil. Abre Chrome y entra a www30.mercantilbanco.com.", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Estado corto y claro para la barra inferior. */
    private fun shortBotStatus(last: String?): String {
        val p = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val head = when {
            !BdvAccessibilityService.isRunning -> "Bot apagado"
            p.getBoolean("automation_active", false) -> "Bot activo"
            else -> "Bot en pausa"
        }
        val tail = last?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
        return if (tail.isBlank()) head else "$head · $tail"
    }

    /** Pinta el punto, el texto y el botón de la barra inferior según el estado real. */
    private fun updateStatusBar() {
        if (!::automationStatus.isInitialized) return
        val p = prefs()
        val running = BdvAccessibilityService.isRunning
        val active = running && p.getBoolean("automation_active", false)
        automationStatus.text = shortBotStatus(p.getString("last_service_status", null))
        val color = when { !running -> coral; active -> primary; else -> Color.rgb(250, 204, 21) }
        (statusDot?.background as? GradientDrawable)?.setColor(color)
        statusAction?.let { b ->
            val (label, tint) = when {
                !running -> "Activar" to coral
                active -> "⏸  Pausar" to Color.rgb(250, 204, 21)
                else -> "▶  Reanudar" to primary
            }
            if (b.text.toString() != label) {
                b.text = label
                b.setTextColor(blend(tint, Color.WHITE, 0.25f))
                b.background = ripple(rounded(intArrayOf(blend(tint, surface, 0.82f), blend(tint, surface, 0.82f)), 12, tint))
            }
        }
    }

    private fun onStatusAction() {
        val p = prefs()
        when {
            !BdvAccessibilityService.isRunning -> showBotInactiveDialog()
            p.getBoolean("automation_active", false) -> {
                p.edit().putBoolean("automation_active", false)
                    .putString("last_service_status", "Bot pausado desde la app.").apply()
                android.widget.Toast.makeText(this, "Bot pausado.", android.widget.Toast.LENGTH_SHORT).show()
            }
            else -> startButtonView?.performClick()
        }
        updateStatusBar()
    }

    /** Aviso "El bot no está activo" con el tema oscuro de la app (sin fondo blanco). */
    private fun showBotInactiveDialog() {
        val dialog = android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = rounded(intArrayOf(Color.rgb(11, 34, 74), Color.rgb(11, 34, 74)), 18, Color.rgb(46, 95, 163))
        }
        box.addView(text("⚠️  El bot no está activo", 18f, Color.WHITE, true))
        box.addView(text(
            "Android detuvo el bot.\n\n1. Toca Abrir Accesibilidad.\n2. Entra en BDV Autoclicker.\n3. Apágalo y enciéndelo.\n4. Vuelve a esta app.",
            14f, Color.WHITE, false
        ).apply { setPadding(0, dp(10), 0, dp(14)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = true
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            stateListAnimator = null
            minHeight = dp(44)
            background = rounded(intArrayOf(color, color), 12)
            setOnClickListener { onClick() }
        }
        row.addView(btn("Cancelar", Color.rgb(71, 85, 105)) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(space(8).apply { layoutParams = LinearLayout.LayoutParams(dp(8), 1) })
        row.addView(btn("Abrir Accesibilidad", primaryDark) {
            dialog.dismiss()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        box.addView(row, fullWidth())
        dialog.setContentView(box)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.show()
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = rounded(intArrayOf(surface, surface), 16, line)
    }

    private fun sectionTitle(title: String, subtitle: String, subtitleColor: Int = Color.rgb(190, 215, 247)): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(2))
        }
        wrap.addView(text(title, 13f, Color.WHITE, true).apply { letterSpacing = 0.06f })
        if (subtitle.isNotBlank()) wrap.addView(text(subtitle, 12f, muted, false).apply { setPadding(0, dp(2), 0, dp(6)) })
        else wrap.addView(space(6))
        return wrap
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    /** Botón tonal: fondo tenue del color, borde del color y texto claro; con onda al tocar. */
    private fun actionButton(label: String, color: Int, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        letterSpacing = 0.02f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(blend(color, Color.WHITE, 0.3f))
        val fill = blend(color, surface, 0.84f)
        background = ripple(rounded(intArrayOf(fill, fill), 12, color))
        stateListAnimator = null
        minHeight = dp(44); minimumHeight = dp(44)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        setOnClickListener { action() }
    }

    private fun ripple(content: android.graphics.drawable.Drawable) = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), content, null
    )

    /** Mezcla a con b: f=0 → a, f=1 → b. */
    private fun blend(a: Int, b: Int, f: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt()
    )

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
        updateStatusBar()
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
            updateStatusBar()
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
                    !effectiveDate.isAfter(today) -> {
                        // Fin de semana o feriado: la fuente devuelve la última
                        // fecha hábil publicada. Se muestra igual, con aviso.
                        rate = candidate
                    }
                    else -> {
                        // Fecha futura distinta de mañana: no se descarta la tasa,
                        // se muestra con aviso para que la usuaria la revise.
                        rate = candidate
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "No se pudo consultar la tasa."
            } finally {
                connection?.disconnect()
            }

            runOnUiThread {
                if (rate != null) {
                    setRateProgrammatically(rate.toString())
                    rateVerifiedToday = true
                    val effective = parseRateDate(date)
                    val currentDate = LocalDate.now(caracasZone)
                    prefs.edit()
                        .putString("bcv_rate", rate.toString())
                        .putString("bcv_rate_date", date)
                        .apply()
                    val ageNow = effective?.let { java.time.temporal.ChronoUnit.DAYS.between(it, currentDate) }
                    rateStatus.text = when {
                        effective == currentDate ->
                            "✓ Tasa BCV vigente hoy · Fecha valor: $date · Fuente: BCV Today"
                        ageNow != null && ageNow in 0..10 ->
                            "⚠️ Última tasa publicada (fecha valor: $date), por fin de semana o feriado. Puedes editarla a mano."
                        else ->
                            "⚠️ Tasa publicada con fecha valor $date. Revísala; puedes editarla a mano."
                    }
                    rateStatus.setTextColor(if (effective == currentDate) green else Color.rgb(255, 190, 92))
                    calculateTotal()
                    if (::balancesStatus.isInitialized) refreshBalanceSummary()
                } else {
                    val cachedRate = prefs.getString("bcv_rate", null)?.toDoubleOrNull()
                    val cachedDate = prefs.getString("bcv_rate_date", "").orEmpty()
                    val cachedEffective = parseRateDate(cachedDate)
                    val currentDate = LocalDate.now(caracasZone)
                    val manualRate = parseAmount(bcvRate.text.toString())?.takeIf { it > 0 }
                    if (cachedRate != null && cachedRate > 0) {
                        // Nunca se borra la tasa: se muestra la última guardada con aviso.
                        if (manualRate == null) setRateProgrammatically(cachedRate.toString())
                        rateVerifiedToday = true
                        val dateLabel = if (cachedEffective != null) "fecha valor: $cachedDate" else "sin fecha"
                        rateStatus.text = "⚠️ Última tasa publicada ($dateLabel). No se pudo actualizar: $error. Puedes editarla a mano."
                        rateStatus.setTextColor(Color.rgb(255, 190, 92))
                        calculateTotal()
                    } else if (manualRate != null) {
                        rateVerifiedToday = true
                        rateStatus.text = "⚠️ No se pudo consultar la tasa ($error). Se usa la tasa escrita a mano."
                        rateStatus.setTextColor(Color.rgb(255, 190, 92))
                        calculateTotal()
                    } else {
                        rateVerifiedToday = false
                        rateStatus.text = "No se pudo consultar la tasa BCV: $error. Escríbela a mano en la casilla."
                        rateStatus.setTextColor(Color.rgb(255, 190, 92))
                        result.text = "Escribe la tasa BCV o pulsa Actualizar tasa."
                    }
                    if (::balancesStatus.isInitialized) refreshBalanceSummary()
                }
            }
        }.start()
    }

    private fun calculateTotal() {
        val requested = parseAmount(amount.text.toString())
        val rate = parseAmount(bcvRate.text.toString())
        // Tasa que usa el bot para comprobar el saldo (actualizada o escrita a mano).
        if (rate != null && rate > 0) getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
            .putString("bot_rate", rate.toString()).apply()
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
