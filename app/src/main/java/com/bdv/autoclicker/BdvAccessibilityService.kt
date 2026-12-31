package com.bdv.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executor
import android.os.Bundle
import android.os.PowerManager
import android.app.KeyguardManager
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.Gravity
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import java.math.BigDecimal
import java.util.Locale

/**
 * Observes visible BDV labels and reports the limit actually displayed.
 * It may click unique, exact "Divisas", "Compra", and non-final "Continuar"
 * controls only when their clickable ancestor is enabled. Any unexpected error
 * or unknown package pauses automation. A visible "Mecanismo cerrado" message
 * resets the navigation sequence. It fills only a uniquely labelled numeric
 * "Monto" field and never reads credentials, OTPs, PINs, biometric data, or
 * clicks final purchase/approval controls.
 */
class BdvAccessibilityService : AccessibilityService() {
    companion object {
        /** true solo mientras Android mantiene el servicio del bot conectado. */
        @Volatile
        @JvmStatic
        var isRunning: Boolean = false
            private set
        /** false = solo el latido continuo navega Divisas → Compra. */
        private const val LEGACY_NAVIGATION = false
        // El formulario completo lo maneja formStep() desde el latido continuo.
        private const val FORM_STEP = true
    }
    private var heartbeatCycles = 0
    // ===== Motor BDV (23-dic G): estado del paso, reintentos y bloqueos =====
    private var formBlockReason = ""
    private var formBlockSignature = ""
    /** Pantalla del formulario donde se bloqueó el paso; solo se libera al cambiar de pantalla real. */
    private var formBlockScreen = ""
    /** Registro en modo «deja pasar los toques» mientras el bot llena el formulario. */
    private var overlayPassThrough = false
    /** Último estado de START visto por el overlay, para registrar cada parada. */
    private var lastOverlayActive: Boolean? = null

    /** Paquetes del diálogo de huella en distintos fabricantes (MIUI, Samsung, etc.). */
    private fun isBiometricPackage(pkg: String): Boolean =
        listOf("systemui", "biometric", "fingerprint", "securitycenter", "securitycore", "faceunlock")
            .any { pkg.contains(it, ignoreCase = true) }
    private var continueSig = ""
    private var continueTaps = 0
    private var lastContinueTapAt = 0L
    private var errorCooldownUntil = 0L
    private var errorRepeats = 0
    private var amountWrites = 0
    private var amountFormat = -1
    private var lastAmountWriteAt = 0L
    private var amountLoggedKey = ""
    private var greyTries = 0
    private var originTries = 0
    private var destTries = 0
    private var accountListOpenedAt = 0L
    private var pickedOriginLast4 = ""
    private var pickedDestLast4 = ""
    private val choiceTries = mutableMapOf<String, Int>()
    private val choiceScrolls = mutableMapOf<String, Int>()
    private val verifiedChoices = mutableSetOf<String>()
    private var compraAttempts = 0
    private var compraGreyLogged = false
    private var lastGreyTapAt = 0L
    private var leftBdvReset = false
    private var biometricVisible = false
    private var lastFormScreen = ""
    // Diagnóstico del latido: por qué no está tocando y desde cuándo.
    private var hbLastTapAt = 0L
    private var hbWaitReason = ""
    private var hbWaitSince = 0L
    private var hbWaitLogged = ""
    private var ocrInFlightSince = 0L
    private var lastEventOcrAt = 0L
    private var lastNoticeTapAt = 0L
    private var lastHeartbeatOcrAt = 0L
    private var lastNotice = ""
    private var lastFilledFieldKey = ""
    private var lastActionKey = ""
    private var lastActionScreenSignature = ""
    private var restartPending = false
    private var unexpectedErrorActive = false
    private var continueRetryLoopActive = false
    private var compraEnableWatchActive = false
    private var lastClickedTarget = ""
    private var lastNavigationScreenSignature = ""
    private var lastObservedForegroundPackage = ""
    // Desired currency is inferred from the BDV field label, never from a hardcoded account number.
    private var pendingAccountKind: String? = null
    private var pendingFormChoiceKey: String? = null
    private var pendingFormChoiceAt = 0L
    private var lastFormActionAt = 0L
    private var formAccountPendingAt = 0L
    private var amountFormatAttempt = 0
    private var bothAccountsSeenAt = 0L
    private var lastChoiceScrollAt = 0L
    private var choiceScrollBackward = false
    private val completedFormChoices = mutableSetOf<String>()
    private var lastDeviceBlockNotice = ""
    private var overlayWindowManager: WindowManager? = null
    private var floatingStartButton: Button? = null
    private var floatingStartParams: WindowManager.LayoutParams? = null
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var floatingButtonDragged = false
    private var ocrInFlight = false
    private var lastOcrTapTarget = ""
    private var lastOcrTapAt = 0L
    private var lastScreenshotRequestAt = 0L
    private var lastNavigationClickAt = 0L
    private var lastSessionToken = 0L
    private var lastCompraGestureAt = 0L
    private var lastDivisasGestureAt = 0L
    // Últimas posiciones donde Divisas / Compra funcionaron (respaldo si Android y OCR no las ven).
    private var rememberedDivisas: android.graphics.PointF? = null
    private var rememberedCompra: android.graphics.PointF? = null
    private var hbOcrMissLoggedCycle = -1
    private var continueGreyTries = 0
    /** 29-dic AA: espera sin apagar START (Continuar no avanza / aviso de BDV). */
    private var holdSig = ""
    private var holdUntil = 0L
    private var holdRounds = 0
    private var laterNoticeLogged = false
    /** 29-dic AB: navegación Divisas → Compra sin toques a ciegas. */
    private var lastAvisoAt = 0L
    private var unknownSince = 0L
    private var navBackPresses = 0
    private var heartbeatActive = false
    private var lastBdvPackage = ""
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { command -> mainHandler.post(command) }
    private var logOverlay: android.widget.TextView? = null
    /** 28-dic V: fuera del banco (com.miui.home u otra app) el LOG se colapsa al chip 📋 LOG. */
    private var overlayOutsideBank = false
    private var outsideFg: String? = null
    private var lastScreenName = ""
    private var lastConfirmTapAt = 0L
    private val statusLogListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key == "last_service_status") {
            val msg = p.getString(key, null)
            if (!msg.isNullOrBlank()) BotLog.add(p, msg)
        }
        if (key == BotLog.KEY || key == "funds_block" || key == "form_block" || key == "visible_balance_usd" || key == "visible_balance_ves" || key == "bdv_logged_in") mainHandler.post { refreshLogOverlay() }
        // Overlay compartido: franja amarilla ↔ LOG sigue al estado del bot (BDV y Mercantil).
        if (key == "automation_active") mainHandler.post { updateFloatingButton() }
        // START / PAUSAR BOT (desde cualquier lugar): reiniciar el estado del paso.
        if (key == "automation_active" && !MercantilBot.isMercantilMode(p)) mainHandler.post { resetFlowState(p, null) }
    }
    /** Módulo Mercantil (web). Solo actúa cuando bank_mode = "mercantil". */
    private val mercantil by lazy { MercantilBot(this, mainHandler) { ownOverlayScreenRects() } }
    private val textRecognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        val logPrefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        logPrefs.registerOnSharedPreferenceChangeListener(statusLogListener)
        BotLog.add(logPrefs, "Servicio de accesibilidad conectado.")
        mainHandler.removeCallbacks(overlayWatchdog)
        mainHandler.post(overlayWatchdog)
        // El control flotante se muestra cuando BDV pasa a primer plano.
        // No se muestra sobre la pantalla de configuración del asistente.
    }

    /**
     * Vigilante independiente de los eventos: cada segundo mira qué app está
     * en primer plano. Si es BDV (también tras cerrar sesión y entrar con otra
     * cuenta), asegura START y el registro, y reanuda el ciclo si está activo.
     * Si es este asistente, retira el control flotante.
     */
    private val overlayWatchdog = object : Runnable {
        override fun run() {
            try {
                val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                val fg = foregroundAppPackage()
                val bdvActive = prefs.getBoolean("automation_active", false) && !MercantilBot.isMercantilMode(prefs)
                val power = getSystemService(POWER_SERVICE) as PowerManager
                val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
                if (bdvActive && (!power.isInteractive || keyguard.isKeyguardLocked)) {
                    if (!leftBdvReset) {
                        leftBdvReset = true
                        resetFlowState(prefs, "Pantalla bloqueada/apagada: ciclo reiniciado. Seguirá al volver a BDV.")
                    }
                } else if (bdvActive && fg != null && !isBdvPackage(fg, prefs) &&
                    !isBiometricPackage(fg) && !biometricOnScreen() && lastBdvPackage.isNotBlank()) {
                    // Salir a com.miui.home / launcher, a esta app o a otra app: reiniciar el ciclo.
                    if (!leftBdvReset) {
                        leftBdvReset = true
                        resetFlowState(
                            prefs,
                            if (fg == packageName) null
                            else if (isLauncherPackage(fg)) "Saliste a la pantalla de inicio ($fg): ciclo reiniciado. Seguirá al volver a BDV."
                            else "Cambiaste de ventana ($fg): ciclo reiniciado. Seguirá al volver a BDV."
                        )
                    }
                }
                // 28-dic V: fuera del banco (inicio u otra app) colapsar el LOG para no tapar la pantalla.
                val outside = fg != null && fg != packageName && !isBiometricPackage(fg) &&
                    !fg.contains("systemui", ignoreCase = true) && !biometricOnScreen() &&
                    (if (MercantilBot.isMercantilMode(prefs)) !MercantilBot.isBrowser(fg) else !isBdvPackage(fg, prefs))
                if (outside && fg != outsideFg) {
                    outsideFg = fg; overlayOutsideBank = true; refreshLogOverlay()
                } else if (!outside && outsideFg != null) {
                    outsideFg = null; overlayOutsideBank = false; refreshLogOverlay()
                }
                if (fg == packageName) {
                    removeFloatingStartButton()
                } else if (MercantilBot.isMercantilMode(prefs)) {
                    if (fg != null && MercantilBot.isBrowser(fg)) {
                        showFloatingStartButton()
                        updateFloatingButton()
                        // Con el bot de Mercantil en marcha el registro deja pasar los toques.
                        setOverlayPassThrough(prefs.getBoolean("automation_active", false))
                        if (prefs.getBoolean("automation_active", false)) mercantil.start()
                    }
                } else if (fg != null && isBdvPackage(fg, prefs)) {
                    showFloatingStartButton()
                    updateFloatingButton()
                    lastBdvPackage = fg
                    if (prefs.getBoolean("automation_active", false)) startHeartbeat()
                }
            } catch (_: Exception) { }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private fun isBdvPackage(pkg: String, prefs: android.content.SharedPreferences): Boolean {
        val expected = prefs.getString("bdv_package", null)
        if (!expected.isNullOrBlank() && pkg.equals(expected, ignoreCase = true)) return true
        return pkg.contains("bdv", ignoreCase = true) || pkg.contains("venezuela", ignoreCase = true)
    }

    private fun foregroundAppPackage(): String? {
        try {
            val appWindow = windows.firstOrNull {
                it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && (it.isActive || it.isFocused)
            } ?: windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            appWindow?.root?.packageName?.toString()?.let { return it }
        } catch (_: Exception) { }
        return rootInActiveWindow?.packageName?.toString()
    }

    private fun showFloatingStartButton() {
        val existing = floatingStartButton
        if (existing != null) {
            val logOk = logOverlay?.isAttachedToWindow == true
            if (existing.isAttachedToWindow && logOk) return
            // Android/MIUI quitó alguna ventana flotante: se vuelven a crear.
            removeFloatingStartButton()
            BotLog.add(getSharedPreferences("bdv_state", MODE_PRIVATE), "Control flotante restaurado sobre BDV.")
        }
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val button = Button(this).apply {
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(5), dp(14), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.rgb(0, 137, 123))
                setStroke(dp(1), Color.WHITE)
            }
            elevation = dp(8).toFloat()
            setOnClickListener {
                val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                if (MercantilBot.isMercantilMode(prefs)) {
                    toggleMercantil(prefs)
                    return@setOnClickListener
                }
                val activate = !prefs.getBoolean("automation_active", false)
                resetFlowState(prefs, null)
                if (activate) { heartbeatCycles = 0; leftBdvReset = false; prefs.edit().remove("funds_block").remove("form_block").apply() }
                prefs.edit()
                    .putBoolean("final_continue_sent", false)
                    .putBoolean("automation_active", activate)
                    .putString(
                        "last_service_status",
                        if (activate) "START pulsado (versión 29-dic AF, el saldo leído ya no detiene el bot). Comprobando la pantalla actual de Banco de Venezuela."
                        else "Automatización pausada desde el botón flotante."
                    ).apply()
                updateFloatingButton()
                if (activate) startHeartbeat()
                if (activate) {
                    mainHandler.post {
                        val activeRoot = rootInActiveWindow
                        val activePackage = activeRoot?.packageName?.toString()
                        val expected = prefs.getString("bdv_package", "").orEmpty()
                        if (!activePackage.isNullOrBlank() &&
                            isExpectedBdvWindow(activePackage, expected)) {
                            val initialEvent = AccessibilityEvent.obtain(
                                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                            )
                            initialEvent.packageName = activePackage
                            try {
                                onAccessibilityEvent(initialEvent)
                            } finally {
                                initialEvent.recycle()
                            }
                        } else {
                            // No apagar START por un retraso momentáneo del árbol de accesibilidad.
                            // La automatización permanece armada; los próximos eventos de BDV
                            // volverán a intentar leer la ventana. Sin ventana exacta no se toca nada.
                            prefs.edit()
                                .putBoolean("automation_active", true)
                                .putString(
                                    "last_service_status",
                                    "START activo. Esperando a que Android entregue la ventana accesible de BDV; no se han enviado clics."
                                ).apply()
                            updateFloatingButton()
                            Toast.makeText(
                                this@BdvAccessibilityService,
                                "START sigue activo. Esperando la pantalla de BDV.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                Toast.makeText(
                    this@BdvAccessibilityService,
                    if (activate) "START activado: buscando Divisas." else "Bot pausado.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = prefs.getInt("floating_start_x", dp(10)).coerceIn(0, (resources.displayMetrics.widthPixels - dp(90)).coerceAtLeast(0))
            y = prefs.getInt("floating_start_y", dp(115)).coerceIn(0, (resources.displayMetrics.heightPixels - dp(60)).coerceAtLeast(0))
        }
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    dragDownRawX = event.rawX
                    dragDownRawY = event.rawY
                    dragStartX = params.x
                    dragStartY = params.y
                    floatingButtonDragged = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragDownRawX
                    val dy = event.rawY - dragDownRawY
                    val threshold = android.view.ViewConfiguration.get(this).scaledTouchSlop
                    if (kotlin.math.abs(dx) > threshold || kotlin.math.abs(dy) > threshold) {
                        floatingButtonDragged = true
                    }
                    if (floatingButtonDragged) {
                        params.x = (dragStartX - dx.toInt()).coerceAtLeast(0)
                        params.y = (dragStartY + dy.toInt()).coerceAtLeast(0)
                        try { wm.updateViewLayout(view, params) } catch (_: Exception) { }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (floatingButtonDragged) {
                        prefs.edit()
                            .putInt("floating_start_x", params.x)
                            .putInt("floating_start_y", params.y)
                            .apply()
                    } else {
                        view.performClick()
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    floatingButtonDragged = false
                    true
                }
                else -> false
            }
        }
        try {
            wm.addView(button, params)
            overlayWindowManager = wm
            floatingStartButton = button
            floatingStartParams = params
            updateFloatingButton()
            showLogOverlay(wm)
        } catch (_: Exception) {
            floatingStartButton = null
            overlayWindowManager = null
        }
    }

    private fun toggleMercantil(prefs: android.content.SharedPreferences) {
        val activate = !prefs.getBoolean("automation_active", false)
        mercantil.reset()
        prefs.edit()
            .putBoolean("automation_active", activate)
            .putString(
                "last_service_status",
                if (activate) "Mercantil: START pulsado (versión 28-dic X, disparo rápido y paso 3 por Aceptar). Leyendo la página."
                else "Mercantil: bot pausado desde el botón flotante."
            ).apply()
        updateFloatingButton()
        if (activate) mercantil.start()
        Toast.makeText(this, if (activate) "START Mercantil activado." else "Bot pausado.", Toast.LENGTH_SHORT).show()
    }

    private fun updateFloatingButton() {
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val active = prefs.getBoolean("automation_active", false)
        val wasActive = lastOverlayActive
        lastOverlayActive = active
        if (wasActive == true && !active) {
            // El bot se detuvo (por la persona o por un bloqueo): dejar el motivo
            // escrito en el registro y en la cabecera, aunque no fuera un bloqueo
            // de formulario o de saldo.
            val reason = prefs.getString("last_service_status", null).orEmpty().trim()
                .ifBlank { "sin motivo registrado" }
            if (!MercantilBot.isMercantilMode(prefs)) {
                prefs.edit().putString("stop_reason", reason).apply()
                if (BotLog.lines(prefs).lastOrNull()?.contains(reason.take(40)) != true) {
                    BotLog.add(prefs, "⛔ BOT DETENIDO: $reason")
                }
            }
            // Bot apagado: la franja amarilla se oculta y se abre el LOG completo.
            prefs.edit().putBoolean("log_overlay_minimized", false).apply()
        } else if (active && wasActive != true) {
            prefs.edit().remove("stop_reason").putBoolean("log_overlay_minimized", false).apply()
            // Al reactivar, la franja vuelve limpia: no repite la última línea del LOG anterior.
            stripSinceLine = BotLog.lines(prefs).lastOrNull()
        }
        // Con el bot parado el registro vuelve a ser tocable y grande.
        if (!active && overlayPassThrough) setOverlayPassThrough(false) else refreshLogOverlay()
        floatingStartButton?.text = if (active) "PAUSAR BOT" else "START"
        // Mientras el bot trabaja, la pantalla no se apaga (los toques del bot
        // no cuentan para Android como actividad del usuario).
        floatingStartButton?.keepScreenOn = active
        logOverlay?.keepScreenOn = active
        floatingStartButton?.contentDescription = if (active) {
            prefs.getString("last_service_status", "Automatización activa").orEmpty()
        } else {
            "Iniciar automatización BDV"
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /** Registro visible encima de BDV. Se puede arrastrar; un toque lo minimiza o lo expande. */
    private var logOverlayParams: WindowManager.LayoutParams? = null
    private var logDownRawX = 0f
    private var logDownRawY = 0f
    private var logStartX = 0
    private var logStartY = 0
    private var logDragged = false
    /** Franja amarilla (bot activo): última línea del LOG al activarse, para mostrarla limpia. */
    private var stripSinceLine: String? = null

    /** Mantiene la ventana flotante dentro de la pantalla. */
    private fun clampOverlay(view: android.view.View, lp: WindowManager.LayoutParams) {
        val dm = resources.displayMetrics
        lp.x = lp.x.coerceIn(0, (dm.widthPixels - view.width).coerceAtLeast(0))
        lp.y = lp.y.coerceIn(0, (dm.heightPixels - view.height).coerceAtLeast(0))
    }

    private fun showLogOverlay(wm: WindowManager) {
        if (logOverlay != null) return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        val tv = android.widget.TextView(this).apply {
            textSize = 10.5f
            setTextColor(Color.rgb(255, 235, 150))
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding(dp(5), dp(2), dp(5), dp(2))
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(200, 0, 0, 0))
                setStroke(dp(1), Color.argb(160, 255, 235, 150))
            }
            maxLines = 5
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("log_overlay_x", dp(6)).coerceIn(0, (resources.displayMetrics.widthPixels - dp(70)).coerceAtLeast(0))
            y = prefs.getInt("log_overlay_y", dp(34)).coerceIn(0, (resources.displayMetrics.heightPixels - dp(40)).coerceAtLeast(0))
        }
        tv.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    logDownRawX = event.rawX
                    logDownRawY = event.rawY
                    logStartX = lp.x
                    logStartY = lp.y
                    logDragged = false
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - logDownRawX
                    val dy = event.rawY - logDownRawY
                    val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) logDragged = true
                    if (logDragged) {
                        lp.x = logStartX + dx.toInt()
                        lp.y = logStartY + dy.toInt()
                        clampOverlay(view, lp)
                        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    if (logDragged) {
                        prefs.edit().putInt("log_overlay_x", lp.x).putInt("log_overlay_y", lp.y).apply()
                    } else if (overlayOutsideBank) {
                        // Chip colapsado fuera del banco: un toque lo vuelve a abrir.
                        overlayOutsideBank = false
                        refreshLogOverlay()
                        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                    } else if (prefs.getBoolean("automation_active", false)) {
                        // Toque corto en la franja amarilla: apaga el bot (mismo camino que
                        // PAUSAR BOT, en BDV y en Mercantil), oculta la franja y abre el LOG.
                        prefs.edit().putBoolean("log_overlay_minimized", false).apply()
                        floatingStartButton?.performClick()
                        refreshLogOverlay()
                        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                    } else {
                        val minimized = !prefs.getBoolean("log_overlay_minimized", false)
                        prefs.edit().putBoolean("log_overlay_minimized", minimized).apply()
                        refreshLogOverlay()
                        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> { logDragged = false; true }
                else -> false
            }
        }
        try {
            wm.addView(tv, lp)
            logOverlay = tv
            logOverlayParams = lp
            refreshLogOverlay()
        } catch (_: Exception) { logOverlay = null; logOverlayParams = null }
    }

    /**
     * Mientras el bot llena el formulario, el registro flotante deja pasar los
     * toques (FLAG_NOT_TOUCHABLE) y se encoge: así un toque sobre una opción de
     * la lista llega a BDV y no al recuadro del registro.
     */
    private fun setOverlayPassThrough(on: Boolean) {
        if (overlayPassThrough == on) return
        overlayPassThrough = on
        val tv = logOverlay
        val lp = logOverlayParams
        if (tv != null && lp != null) {
            // Sin FLAG_NOT_TOUCHABLE: la franja siempre se puede arrastrar y tocar.
            // Los toques del bot ya evitan su rectángulo (ownOverlayScreenRects).
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { overlayWindowManager?.updateViewLayout(tv, lp) } catch (_: Exception) { }
        }
        refreshLogOverlay()
    }

    /** Rectángulos en pantalla del registro y del botón START (para no tocar encima). */
    private fun ownOverlayScreenRects(): List<android.graphics.Rect> =
        listOfNotNull(logOverlay, floatingStartButton).mapNotNull { v ->
            if (!v.isAttachedToWindow || v.width <= 0 || v.height <= 0) return@mapNotNull null
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            android.graphics.Rect(loc[0] - 8, loc[1] - 8, loc[0] + v.width + 8, loc[1] + v.height + 8)
        }

    /**
     * Elige una opción de una lista desplegable de BDV:
     *  intento impar → clic semántico en la fila clicable (no depende de la posición);
     *  intento par   → toque real dentro de la fila, en un punto que no esté
     *                  debajo del registro ni del botón START.
     */
    private fun pickListOption(node: AccessibilityNodeInfo, rect: android.graphics.Rect, attempt: Int): String {
        var row: AccessibilityNodeInfo? = null
        var p: AccessibilityNodeInfo? = node
        var d = 0
        while (p != null && d < 7) {
            if (p.isClickable && p.isVisibleToUser && p.isEnabled) { row = p; break }
            p = p.parent; d++
        }
        val rowNode: AccessibilityNodeInfo? = row
        val rowRect = android.graphics.Rect()
        if (rowNode != null) rowNode.getBoundsInScreen(rowRect) else rowRect.set(rect)
        fun semantic(): String {
            if (rowNode != null && rowNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "clic en la fila de la opción"
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "clic en la opción"
            if (node.performAction(AccessibilityNodeInfo.ACTION_SELECT)) return "opción seleccionada"
            return ""
        }
        fun gesture(): String {
            if (rowRect.isEmpty) return ""
            val own = ownOverlayScreenRects()
            val y = rowRect.exactCenterY()
            val xs = listOf(rowRect.exactCenterX(), rowRect.left + rowRect.width() * 0.2f, rowRect.left + rowRect.width() * 0.8f)
            val x = xs.firstOrNull { x -> own.none { it.contains(x.toInt(), y.toInt()) } } ?: return ""
            return if (sendTap(x, y)) "toque en la fila (fuera del registro)" else ""
        }
        return if (attempt % 2 == 1) semantic().ifEmpty { gesture() } else gesture().ifEmpty { semantic() }
    }

    private fun refreshLogOverlay() {
        val tv = logOverlay ?: return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (overlayOutsideBank) {
            // 28-dic V: fuera del banco, solo el chip (no tapa la pantalla de inicio ni otras apps).
            tv.textSize = 10.5f
            tv.maxLines = 1
            tv.maxWidth = Int.MAX_VALUE
            tv.text = "\uD83D\uDCCB LOG"
            return
        }
        if (prefs.getBoolean("automation_active", false)) {
            // Bot activo (BDV o Mercantil): solo la franja amarilla con hora y estado.
            val last = BotLog.lines(prefs).lastOrNull()
            tv.textSize = 11f
            tv.maxLines = 2
            tv.maxWidth = (resources.displayMetrics.widthPixels * 0.7f).toInt()
            tv.text = if (last == null || last == stripSinceLine) {
                java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + "  ▶ Bot activo (toca = apagar y ver LOG)"
            } else last
            return
        }
        if (prefs.getBoolean("log_overlay_minimized", false)) {
            tv.textSize = 10.5f
            tv.maxLines = 1
            tv.maxWidth = Int.MAX_VALUE
            tv.text = "\uD83D\uDCCB LOG"
            return
        }
        // Durante el formulario el registro se encoge para no tapar las listas.
        // Con el bot parado se agranda y muestra más líneas, con el motivo arriba.
        val activeNow = prefs.getBoolean("automation_active", false)
        // 28-dic V: LOG compacto (máx. 5 líneas, ancho moderado, fuente pequeña). Lo más
        // reciente va arriba para que el motivo de parada nunca quede cortado.
        tv.textSize = 10.5f
        tv.maxWidth = (resources.displayMetrics.widthPixels * if (overlayPassThrough) 0.6f else 0.72f).toInt()
        tv.maxLines = if (overlayPassThrough) 4 else 5
        val lines = BotLog.lines(prefs).takeLast(if (overlayPassThrough) 3 else 4).reversed()
        val body = if (lines.isEmpty()) "Registro del bot: sin acciones." else lines.joinToString("\n")
        // Primera línea fija: saldo en dólares leído de BDV (o "no disponible").
        val usd = prefs.getString("visible_balance_usd", null)?.takeIf { it.isNotBlank() }
        val fundsBlock = prefs.getString("funds_block", null)
        val formBlock = prefs.getString("form_block", null)
        // En Mercantil no se muestra el saldo de BDV (confundía): solo el registro.
        if (MercantilBot.isMercantilMode(prefs)) {
            tv.text = (if (overlayPassThrough) "" else "\uD83D\uDCCB LOG (toca = ocultar · arrastra = mover)\n") + body
            return
        }
        val stopReason = prefs.getString("stop_reason", null)?.takeIf { !activeNow && it.isNotBlank() }
        val header = when {
            fundsBlock != null -> fundsBlock
            formBlock != null -> formBlock
            stopReason != null -> "⛔ Bot detenido: $stopReason"
            usd != null -> "\uD83D\uDCB5 Saldo USD: $usd"
            prefs.getBoolean("bdv_logged_in", false) -> "\uD83D\uDCB5 Saldo USD: no disponible (BDV no lo muestra en esta pantalla)"
            else -> "\uD83D\uDCB5 Saldo USD: no disponible (inicia sesión en BDV)"
        }
        tv.text = header + "\n" + body
    }

    private fun removeFloatingStartButton() {
        logOverlay?.let { v -> try { overlayWindowManager?.removeView(v) } catch (_: Exception) { } }
        logOverlay = null
        logOverlayParams = null
        val button = floatingStartButton ?: return
        try { overlayWindowManager?.removeView(button) } catch (_: Exception) { }
        floatingStartButton = null
        floatingStartParams = null
        overlayWindowManager = null
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        isRunning = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(overlayWatchdog)
        removeFloatingStartButton()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null ||
            (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
             event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
             event.eventType != AccessibilityEvent.TYPE_VIEW_SCROLLED &&
             event.eventType != AccessibilityEvent.TYPE_VIEW_CLICKED &&
             event.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
             event.eventType != AccessibilityEvent.TYPE_WINDOWS_CHANGED)) return

        val packageName = event.packageName?.toString() ?: return
        if (packageName == this.packageName) {
            // El clic del propio botón flotante también genera eventos con el
            // paquete de esta app. Ignorarlos evita que START se quite a sí mismo.
            // Solo retirar el overlay cuando se abre realmente nuestra Activity.
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val foregroundPackage = rootInActiveWindow?.packageName?.toString()
                if (foregroundPackage == this.packageName) removeFloatingStartButton()
            }
            return
        }
        // Modo Mercantil: el flujo de BDV no procesa eventos (lo hace MercantilBot).
        if (MercantilBot.isMercantilMode(getSharedPreferences("bdv_state", MODE_PRIVATE))) return

        // The launcher stores the exact package it opened. Prefer that identity
        // over guessing from a package-name substring (BDV may use a wrapper).
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)

        // Android's biometric dialog is owned by SystemUI, not by the BDV app.
        // Observe only public prompt labels; never read fingerprint data or
        // interact with the system authentication dialog.
        val isSystemUi = packageName.contains("systemui", ignoreCase = true)
        if (isSystemUi && prefs.getBoolean("automation_active", false)) {
            val systemRoot = rootInActiveWindow
            val promptLabels = mutableListOf<String>()
            fun collectPromptLabels(node: AccessibilityNodeInfo?) {
                if (node == null || promptLabels.size >= 60) return
                if (!node.isEditable) {
                    node.text?.toString()?.takeIf { it.isNotBlank() }?.let(promptLabels::add)
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(promptLabels::add)
                }
                for (i in 0 until node.childCount) collectPromptLabels(node.getChild(i))
            }
            collectPromptLabels(systemRoot)
            val promptText = promptLabels.joinToString(" ").lowercase()
            // Save a read-only signature of the BDV window behind the system
            // prompt when Android exposes it. This prevents treating a merely
            // dismissed/cancelled prompt as a successful authentication.
            val expectedForBiometric = prefs.getString("bdv_package", "").orEmpty()
            val bdvBehindPrompt = windows.asSequence().mapNotNull { it.root }
                .firstOrNull { isExpectedBdvWindow(it.packageName?.toString(), expectedForBiometric) }
            if (bdvBehindPrompt != null) {
                val backgroundLabels = mutableListOf<String>()
                fun collectBackground(node: AccessibilityNodeInfo?) {
                    if (node == null || backgroundLabels.size >= 100) return
                    if (!node.isEditable) {
                        node.text?.toString()?.takeIf { it.isNotBlank() }?.let(backgroundLabels::add)
                        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(backgroundLabels::add)
                    }
                    for (i in 0 until node.childCount) collectBackground(node.getChild(i))
                }
                collectBackground(bdvBehindPrompt)
                prefs.edit().putString(
                    "biometric_origin_signature",
                    backgroundLabels.joinToString("|").lowercase().take(1200)
                ).apply()
            }
            val biometricPrompt = listOf(
                "fingerprint", "touch the sensor", "touch sensor", "use fingerprint",
                "huella", "sensor de huella", "biométr", "biometric"
            ).any { promptText.contains(it) }
            if (biometricPrompt) {
                val firstPromptEvent = !prefs.getBoolean("biometric_prompt_pending", false)
                prefs.edit()
                    .putBoolean("biometric_prompt_pending", true)
                    .putString("last_service_status", "Autenticación biométrica de Android detectada. Coloca tu huella en el sensor; el bot está esperando y no tocará el diálogo.")
                    .apply()
                if (firstPromptEvent) {
                    Toast.makeText(this, "Banco solicita tu huella. Coloca el dedo; el bot esperará.", Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        val sessionToken = prefs.getLong("session_token", 0L)
        if (sessionToken != lastSessionToken) {
            lastSessionToken = sessionToken
            pendingAccountKind = null
            pendingFormChoiceKey = null
            lastFilledFieldKey = ""
            lastActionKey = ""
            lastActionScreenSignature = ""
            lastClickedTarget = ""
            lastOcrTapTarget = ""
            lastOcrTapAt = 0L
            lastNavigationClickAt = 0L
            restartPending = false
            unexpectedErrorActive = false
            lastNotice = ""
        }
        val expectedPackage = prefs.getString("bdv_package", null)
        val matchesConfiguredPackage = !expectedPackage.isNullOrBlank() &&
            packageName.equals(expectedPackage, ignoreCase = true)
        val matchesLegacyName = packageName.contains("bdv", ignoreCase = true) ||
            packageName.contains("venezuela", ignoreCase = true)
        if (!matchesConfiguredPackage && !matchesLegacyName) return

        // Mostrar START/PAUSAR dentro de BDV, incluso cuando la automatización está pausada.
        // El overlay es del propio AccessibilityService y no requiere permiso genérico de superposición.
        showFloatingStartButton()
        updateFloatingButton()
        lastBdvPackage = packageName
        if (prefs.getBoolean("automation_active", false)) startHeartbeat()

        // La lectura de saldos BDV debe funcionar también con el bot pausado.
        // START controla los clics, no la observación de la pantalla del banco.

        // Accessibility clicks cannot work reliably while Android is locked or
        // the display is off. Pause safely and tell the user what to correct.
        val power = getSystemService(POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val deviceBlock = when {
            !power.isInteractive -> "Pantalla apagada: enciende y desbloquea el teléfono para que el bot pueda tocar BDV."
            keyguard.isKeyguardLocked -> "Android está bloqueado: desbloquea el teléfono; el bot no puede saltarse el bloqueo."
            else -> ""
        }
        if (deviceBlock.isNotBlank()) {
            prefs.edit().putString("last_service_status", deviceBlock).apply()
            if (deviceBlock != lastDeviceBlockNotice) {
                lastDeviceBlockNotice = deviceBlock
                Toast.makeText(this, deviceBlock, Toast.LENGTH_LONG).show()
            }
            return
        }
        lastDeviceBlockNotice = ""

        val root = rootInActiveWindow
        if (root == null) {
            prefs.edit().putString("last_service_status", "BDV emitió un evento, pero Android no entregó la ventana accesible.").apply()
            return
        }
        if (prefs.getBoolean("biometric_prompt_pending", false) &&
            !isExpectedBdvWindow(root.packageName?.toString(), expectedPackage.orEmpty())) {
            prefs.edit().putString(
                "last_service_status",
                "La ventana biométrica sigue delante de BDV. Esperando sin ejecutar clics."
            ).apply()
            return
        }
        prefs.edit().putString("last_service_status", "Ventana BDV detectada; analizando controles visibles.").apply()
        val labels = mutableListOf<String>()

        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null || labels.size >= 160) return
            val cls = node.className?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            // Never inspect editable fields, where sensitive or entered values may appear.
            if (!node.isEditable && !cls.contains("EditText", true)) {
                if (text.isNotBlank()) labels.add(text)
                if (desc.isNotBlank()) labels.add(desc)
            }
            // BDV pone "Monto:", "Cuenta destino:" como rótulo (hint) del campo.
            node.hintText?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { labels.add(it.trimEnd(':').trim()) }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }

        collect(root)
        // Evento vacío de accesibilidad (BDV redibujando): no cambiar la sesión
        // ni los saldos por él.
        if (labels.isEmpty()) return
        val joined = labels.joinToString(" ").lowercase()

        // Cierre de sesión / pantalla de login de BDV: borrar los saldos guardados
        // de la cuenta en bolívares y en dólares para no mostrar datos viejos.
        val joinedPlain = java.text.Normalizer.normalize(joined, java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
        val bdvHasBalanceHeading = joinedPlain.contains("saldo cuenta") || joinedPlain.contains("saldo disponible")
        val bdvLoginScreen = !bdvHasBalanceHeading && (
            listOf(
                "olvidaste tu contrasena", "olvide mi contrasena", "olvidaste tu usuario",
                "sesion expirada", "sesion ha expirado", "tu sesion expiro", "sesion finalizada",
                "cerraste sesion", "has cerrado sesion", "cierre de sesion exitoso", "hasta pronto"
            ).any { joinedPlain.contains(it) } ||
                labels.any {
                    val l = java.text.Normalizer.normalize(it.trim().lowercase(), java.text.Normalizer.Form.NFD)
                        .replace(Regex("""\p{Mn}+"""), "")
                    l == "iniciar sesion" || l == "ingresar" || l == "entrar" || l == "contrasena" ||
                        l == "usuario" || l == "clave" || l == "olvidaste tu clave" || l == "olvide mi clave" ||
                        l == "ingresa tu usuario" || l == "ingresa tu clave"
                }
            )
        if (bdvLoginScreen && (prefs.getBoolean("bdv_logged_in", false) ||
                prefs.getString("visible_balance_ves", null) != null ||
                prefs.getString("visible_balance_usd", null) != null)) {
            prefs.edit()
                .remove("visible_balance_ves")
                .remove("visible_balance_usd")
                .remove("visible_balance_updated_at")
                .remove("limit_text")
                .remove("limit_usd")
                .putBoolean("bdv_logged_in", false)
                .putString("last_service_status", "Sesión BDV cerrada: saldos borrados.")
                .apply()
        }
        if (bdvLoginScreen) return

        // A transaction receipt/detail is not a navigation screen. BDV can leave
        // the account carousel visible behind this sheet; never tap through it.
        val transactionDetailSignals = listOf(
            "número de comprobante", "numero de comprobante",
            "operación cambiaria", "operacion cambiaria"
        ).count { joined.contains(it) }
        val transactionDetailVisible = transactionDetailSignals >= 2 ||
            ((joined.contains("número de comprobante") || joined.contains("numero de comprobante")) &&
                joined.contains("fecha") && joined.contains("hora"))
        if (transactionDetailVisible) {
            compraEnableWatchActive = false
            prefs.edit().putString(
                "last_service_status",
                "Detalle de operación detectado. Navegación automática bloqueada para no tocar movimientos ni comprobantes; vuelve a Inicio y pulsa START."
            ).apply()
            return
        }

        val bdvBiometricPrompt = listOf(
            "huella", "biométr", "biometric", "fingerprint", "coloque el dedo",
            "coloca tu dedo", "autenticación biométrica"
        ).any { joined.contains(it) }
        if (bdvBiometricPrompt) {
            val firstPromptEvent = !prefs.getBoolean("biometric_prompt_pending", false)
            prefs.edit()
                .putBoolean("biometric_prompt_pending", true)
                .putString("last_service_status", "BDV solicita autenticación biométrica. Coloca tu huella; el bot espera sin pulsar controles.")
                .apply()
            if (firstPromptEvent) {
                Toast.makeText(this, "BDV solicita tu huella. Coloca el dedo para continuar.", Toast.LENGTH_LONG).show()
            }
            return
        }

        if (prefs.getBoolean("biometric_prompt_pending", false)) {
            val authFailure = listOf(
                "no se reconoció", "no se reconocio", "inténtalo de nuevo",
                "intentelo de nuevo", "huella incorrecta", "autenticación cancelada",
                "autenticacion cancelada", "cancelado"
            ).any { joined.contains(it) }
            if (authFailure) {
                prefs.edit()
                    .putBoolean("biometric_prompt_pending", false)
                    .putString("last_service_status", "Huella no validada o cancelada. El bot sigue: volverá a tocar Continuar y BDV pedirá la huella otra vez.")
                    .apply()
                return
            }
            val originSignature = prefs.getString("biometric_origin_signature", "").orEmpty()
            val currentSignature = labels.joinToString("|").lowercase().take(1200)
            val screenAdvanced = originSignature.isNotBlank() &&
                currentSignature.isNotBlank() && currentSignature != originSignature
            prefs.edit()
                .putBoolean("biometric_prompt_pending", false)
                .remove("biometric_origin_signature")
                .apply()
            prefs.edit().putString(
                "last_service_status",
                if (screenAdvanced) "Huella aceptada: BDV pasó a la siguiente pantalla. El bot continúa."
                else "Ventana de huella cerrada; BDV sigue en la misma pantalla. El bot continúa."
            ).apply()
            Toast.makeText(this, "BDV avanzó después de la autenticación; retomando el flujo.", Toast.LENGTH_SHORT).show()
        }

        if (handleInsufficientBalance(prefs, root, joined)) return

        // Este aviso es un límite diario, no un éxito ni un error transitorio.
        // Se detiene el bot para que la persona decida cómo continuar.
        if (joined.contains("excediste el límite de tu compra diaria") ||
            joined.contains("excediste el limite de tu compra diaria")) {
            prefs.edit().putBoolean("automation_active", false)
                .putString("last_service_status", "BDV indicó que excediste el límite diario. Bot detenido; no se intentará otra compra.").apply()
            updateFloatingButton()
            if (lastNotice != "daily_limit") {
                lastNotice = "daily_limit"
                Toast.makeText(this, "BDV indicó que excediste el límite diario. Bot detenido.", Toast.LENGTH_LONG).show()
            }
            return
        }

        // Read only the visible, non-editable "Saldo disponible" labels from BDV.
        // Keep the two currencies separate and never inspect editable account fields.
        val normalizedLabels = labels.map { it.trim().replace(Regex("""\s+"""), " ") }
        val visibleBalances = normalizedLabels.filter { it.contains("saldo disponible", ignoreCase = true) }
        fun nearbyAccountBalance(accountName: String, currencyPattern: Regex): String? {
            val index = normalizedLabels.indexOfFirst { it.contains(accountName, ignoreCase = true) }
            if (index < 0) return null
            return normalizedLabels.drop(index).take(5).firstOrNull {
                currencyPattern.containsMatchIn(it) && Regex("""[0-9][0-9.,]*""").containsMatchIn(it)
            }
        }
        val vesBalanceRaw = visibleBalances.firstOrNull {
            it.contains("Bs", ignoreCase = true) || it.contains("bolívar", ignoreCase = true) ||
                it.contains("bolivar", ignoreCase = true)
        } ?: nearbyAccountBalance("Saldo Cuenta Corriente", Regex("""(?i)Bs\.?|bol[ií]vares?"""))
        val usdBalanceRaw = visibleBalances.firstOrNull {
            it.contains("$") || it.contains("USD", ignoreCase = true) ||
                it.contains("dólar", ignoreCase = true) || it.contains("dolar", ignoreCase = true)
        } ?: nearbyAccountBalance("Saldo Cuenta USD", Regex("""(?i)\$|USD|d[oó]lares?"""))
            ?: normalizedLabels.firstOrNull {
                // Inicio de BDV: tarjeta de la cuenta en dólares ("USD 12,34" o "$ 12,34").
                Regex("""(?i)^(USD|US\$|\$)\s*[0-9][0-9.,]*$|^[0-9][0-9.,]*\s*(USD|US\$|\$)$""").matches(it.trim()) &&
                    !it.contains("500.00") && !it.contains("500,00")
            }
        // No exigir igualdad exacta: BDV a veces entrega el encabezado y el
        // importe unidos en un mismo nodo accesible (o con texto adicional).
        val hasVesAccountHeading = normalizedLabels.any {
            it.contains("Saldo Cuenta Corriente", true)
        }
        val hasUsdAccountHeading = normalizedLabels.any {
            it.contains("Saldo Cuenta USD", true)
        }
        val purchaseFormVisible = normalizedLabels.any { label ->
            label.equals("Cuenta a debitar", true) || label.equals("Cuenta destino", true) ||
                label.equals("Destino de los fondos", true) || label.equals("Monto", true) ||
                label.startsWith("Monto máximo", true)
        }
        // Una pantalla de cuenta también puede exponer solo "Saldo disponible"
        // sin repetir el encabezado de la cuenta. Nunca aceptar esa evidencia
        // dentro del formulario de compra.
        val currentAccountScreen = !purchaseFormVisible && (
            hasVesAccountHeading || hasUsdAccountHeading ||
                (visibleBalances.isNotEmpty() && (vesBalanceRaw != null || usdBalanceRaw != null))
        )
        fun cleanBalanceLabel(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return raw.replace(Regex("(?i)^\\s*Saldo\\s+Cuenta\\s+(Corriente|USD)\\s*:?\\s*"), "").trim()
                .takeIf { it.isNotBlank() }
        }
        val vesBalance = cleanBalanceLabel(vesBalanceRaw)
        val usdBalance = cleanBalanceLabel(usdBalanceRaw)
        if (!joined.contains("mecanismo cerrado") && !restartPending) {
            // Guardar el último saldo leído y NO borrarlo al cambiar de pantalla
            // (antes se borraba al abrir Divisas y la app mostraba "sin saldo").
            // Sesión activa solo con evidencia real de BDV con sesión iniciada
            // (saldos, Divisas o el formulario), nunca por un evento cualquiera.
            val sessionEvidence = bdvHasBalanceHeading || purchaseFormVisible ||
                labels.any { it.trim().equals("Divisas", true) }
            val edit = prefs.edit()
            if (sessionEvidence) {
                if (!prefs.getBoolean("bdv_logged_in", false)) {
                    // Sesión nueva: descartar saldos de una sesión anterior.
                    edit.remove("visible_balance_ves").remove("visible_balance_usd")
                        .remove("visible_balance_updated_at")
                }
                edit.putBoolean("bdv_logged_in", true)
            }
            if (currentAccountScreen && (vesBalance != null || usdBalance != null)) {
                if (vesBalance != null) edit.putString("visible_balance_ves", vesBalance)
                if (usdBalance != null) edit.putString("visible_balance_usd", usdBalance)
                edit.putLong("visible_balance_updated_at", System.currentTimeMillis())
            }
            edit.apply()
        }

        // La lectura de saldos continúa incluso con START pausado. Si BDV dibuja
        // las cifras fuera del árbol accesible, OCR solo lectura intenta extraerlas.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            (vesBalance == null || usdBalance == null) &&
            !purchaseFormVisible) {
            requestOcrNavigation(packageName, allowNavigationTapsRequested = false)
        }

        // Si START está pausado, terminamos después de actualizar los saldos.
        // La observación es continua; los clics de navegación siguen requiriendo START.
        if (!prefs.getBoolean("automation_active", false)) return

        // El formulario (cuentas, monto, Destino, Actividad) lo maneja solo el latido.
        // Aquí no se navega ni se leen avisos mientras está en curso: evita mezclar
        // una lista abierta con «BDV cerró temporalmente Compra».
        if (lastScreenName.startsWith("Pantalla") || pendingFormChoiceKey != null ||
            pendingAccountKind != null || formBlockReason.isNotEmpty() ||
            (lastFormActionAt > 0L && System.currentTimeMillis() - lastFormActionAt < 8000L)) {
            updateFloatingButton()
            return
        }

        // Fallback for BDV screens rendered as a canvas/WebView whose controls
        // are absent from Android's accessibility tree. OCR stays on-device;
        // it only looks for the two navigation labels and never taps a purchase.
        val hasDivisasAccessibilityLabel = labels.any {
            it.trim().equals("Divisas", true)
        }
        val hasCompraAccessibilityLabel = labels.any {
            it.trim().equals("Compra", true)
        }
        // Detectar el regreso al menú Divisas cuando Compra desaparece.
        // No depender de Venta ni Retiro: el asistente nunca debe pulsarlos.
        val purchaseFormAlreadyVisible = labels.any {
            val value = it.trim().trimEnd(':')
            value.equals("Cuenta a debitar", true) || value.equals("Cuenta destino", true) ||
                value.equals("Destino de los fondos", true) || value.equals("Monto", true) ||
                value.startsWith("Monto máximo", true)
        }
        val returnedToDivisasMenu = lastClickedTarget.equals("Compra", true) &&
            hasDivisasAccessibilityLabel && !hasCompraAccessibilityLabel && !purchaseFormAlreadyVisible
        if (returnedToDivisasMenu) {
            lastClickedTarget = ""
            lastOcrTapTarget = ""
            lastOcrTapAt = 0L
            lastNavigationClickAt = 0L
            lastActionKey = ""
            lastActionScreenSignature = ""
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putString("last_service_status", "Regreso al menú Divisas detectado. Reiniciando navegación.")
                .apply()
        }
        // If BDV exposes Divisas but omits Compra from its accessibility tree
        // after the first tap, OCR must still inspect the screen. Otherwise the
        // service sees Divisas forever and never discovers the Compra option.
        val menuMayBeCanvasOnly = hasDivisasAccessibilityLabel &&
            lastClickedTarget.equals("Divisas", ignoreCase = true) &&
            !hasCompraAccessibilityLabel
        val noNavigationLabels = !hasDivisasAccessibilityLabel && !hasCompraAccessibilityLabel
        // If Android exposes only "Compra", do not assume Divisas was opened:
        // the Divisas menu entry may be missing from the accessibility tree.
        // Force a full-screen OCR pass so the visible Divisas label is found
        // and tapped before Compra, rather than skipping straight to Compra.
        val compraWithoutDivisasNeedsOcr = hasCompraAccessibilityLabel &&
            !hasDivisasAccessibilityLabel &&
            !lastClickedTarget.equals("Divisas", ignoreCase = true)
        val amountScreenNeedsOcr = labels.any { it.trim().trimEnd(':').equals("Monto", true) } &&
            !joined.contains("monto máximo")
        // After the first Continue, the maximum may be drawn in a WebView/canvas
        // and the screen may still expose a generic "Compra" label. Force a
        // read-only OCR pass until the per-purchase maximum is found.
        val probeNeedsLimitOcr = prefs.getBoolean("probe_submitted", false) &&
            !prefs.getBoolean("final_amount_submitted", false) &&
            !prefs.getBoolean("limit_back_sent", false) &&
            !joined.contains("monto máximo")
        val navigationRestartNeedsOcr = returnedToDivisasMenu
        if ((noNavigationLabels || menuMayBeCanvasOnly || compraWithoutDivisasNeedsOcr ||
                navigationRestartNeedsOcr || amountScreenNeedsOcr || probeNeedsLimitOcr) &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            requestOcrNavigation(
                packageName,
                allowNavigationTapsRequested = !amountScreenNeedsOcr && !probeNeedsLimitOcr
            )
        }
        // Keep a successful tap latched while its label remains on the same
        // screen. A timeout alone is not proof that BDV navigated; clearing it
        // caused repeated taps on Divisas/Compra when BDV ignored an action.
        if (lastClickedTarget.isNotBlank() && labels.isNotEmpty() &&
            labels.none { it.trim().equals(lastClickedTarget, ignoreCase = true) } &&
            !(lastClickedTarget.equals("Divisas", ignoreCase = true) &&
                (hasCompraAccessibilityLabel || compraEnableWatchActive))) {
            lastClickedTarget = ""
            lastNavigationClickAt = 0L
        }
        val mechanismClosed = joined.contains("mecanismo cerrado")
        // Normalizar acentos antes de reconocer el aviso: BDV/Android puede
        // entregar el mismo texto con o sin tildes y con saltos de línea.
        val normalizedNoticeText = joined
            .replace('á', 'a').replace('é', 'e').replace('í', 'i')
            .replace('ó', 'o').replace('ú', 'u')
        val temporaryExchangeNotice =
            normalizedNoticeText.contains("las operaciones cambiarias estaran disponibles mas tarde") ||
                (normalizedNoticeText.contains("operaciones cambiarias") &&
                    normalizedNoticeText.contains("intenta luego"))
        // BDV can close the Compra submenu immediately after showing
        // "operación cerrada". Treat that notice as the end of this menu
        // attempt: dismiss it, release the Divisas latch and let the normal
        // navigation loop tap Divisas again when the root menu reappears.
        val operationClosedNotice =
            normalizedNoticeText.contains("operacion cerrada") ||
                normalizedNoticeText.contains("operacion esta cerrada") ||
                normalizedNoticeText.contains("operacion se encuentra cerrada")
        val unexpectedError = joined.contains("error inesperado")

        if (operationClosedNotice) {
            compraEnableWatchActive = false
            lastClickedTarget = ""
            lastActionKey = ""
            lastActionScreenSignature = ""
            lastOcrTapTarget = ""
            lastOcrTapAt = 0L
            lastNavigationClickAt = 0L
            prefs.edit().putString(
                "last_service_status",
                "BDV indicó Operación cerrada; cerrando aviso y volviendo a desplegar Divisas."
            ).apply()
            clickUniqueExactLabel(root, "Aceptar")
            updateFloatingButton()
            return
        }

        if (temporaryExchangeNotice) {
            // El aviso es temporal: cerrar solo su Aceptar y mantener un sondeo
            // real del menú. El watcher vuelve a revisar cada segundo y pulsa
            // Compra únicamente cuando el control aparece habilitado.
            lastClickedTarget = "Divisas"
            lastActionKey = ""
            lastActionScreenSignature = ""
            compraEnableWatchActive = false
            val status = "BDV cerró temporalmente Compra. Esperando y revisando cada 1 s."
            if (prefs.getString("last_service_status", "") != status) {
                prefs.edit().putString("last_service_status", status).apply()
            }
            clickUniqueExactLabel(root, "Aceptar")
            startCompraEnableWatch(packageName)
            updateFloatingButton()
            return
        }

        // "Mecanismo cerrado" is the only error that resets the flow.
        // Reset once, then wait for BDV to expose its Divisas menu again.
        if (mechanismClosed && !restartPending) {
            restartPending = true
            lastActionKey = ""
            lastActionScreenSignature = ""
            lastFilledFieldKey = ""
            lastClickedTarget = ""
            // El mecanismo cerró: el máximo anterior ya caducó. No volver a
            // lanzar la prueba de 500; esperar el nuevo límite que muestre BDV.
            flowResetForNewLimit(prefs)
            Toast.makeText(this, "Mecanismo cerrado. Descartando el límite anterior; consultaré el nuevo monto al reabrir Compra.", Toast.LENGTH_LONG).show()
        }
        if (mechanismClosed) {
            // Close only the exact, unique acknowledgement of this notice.
            // The restart remains pending until the Divisas menu is visible.
            val closeKey = "$packageName:${root.windowId}:MecanismoCerradoAceptar"
            if (closeKey != lastActionKey && clickUniqueExactLabel(root, "Aceptar")) {
                lastActionKey = closeKey
                lastActionScreenSignature = "mecanismo cerrado"
            }
        }

        // An unexpected error is not safe to dismiss or retry automatically.
        // Pause immediately and require a fresh user START after the user has
        // inspected the message. Never press Aceptar or Continuar on an unknown
        // dialog, even if the underlying form is still visible.
        val inPurchaseFlow = purchaseFormVisible || prefs.getBoolean("probe_submitted", false)
        if (unexpectedError && !inPurchaseFlow) {
            // Antes de llegar al formulario un error del banco no detiene el
            // autoclic: el latido cierra el aviso y vuelve a Divisas.
            prefs.edit().putString("last_service_status", "BDV mostró un error; cerrando aviso y reintentando Divisas.").apply()
            return
        }
        if (unexpectedError) {
            // Nunca detener el bot por un error de BDV: el latido cierra el
            // aviso y vuelve a tocar Continuar (solo "Mecanismo cerrado" reinicia).
            unexpectedErrorActive = true
            prefs.edit().putString("last_service_status", "BDV mostró un error; el bot lo cierra y sigue con Continuar.").apply()
            return
        } else if (unexpectedErrorActive) {
            unexpectedErrorActive = false
        }

        // Account selection is semantic: infer the required currency from the
        // selector label, open that selector, then choose only one visible option
        // whose account type clearly matches. No account number is hardcoded.
        if (!FORM_STEP && !unexpectedError && !mechanismClosed) {
            val originSelector = listOf("Cuenta a debitar", "Cuenta de origen", "Cuenta origen", "Cuenta en bolívares a debitar", "Cuenta en bolivares a debitar")
                .firstOrNull { wanted -> labels.any { it.trim().trimEnd(':').equals(wanted, ignoreCase = true) } }
            val destinationSelector = listOf("Cuenta destino", "Cuenta de destino", "Cuenta en dólares de destino", "Cuenta en dolares de destino")
                .firstOrNull { wanted -> labels.any { it.trim().trimEnd(':').equals(wanted, ignoreCase = true) } }

            if (pendingAccountKind == null &&
                !prefs.getBoolean("origin_account_selected", false) &&
                originSelector != null && clickUniqueExactLabel(root, originSelector)) {
                pendingAccountKind = "VES"
                lastClickedTarget = originSelector
            } else if (pendingAccountKind == null &&
                prefs.getBoolean("origin_account_selected", false) &&
                !prefs.getBoolean("destination_account_selected", false) &&
                destinationSelector != null && clickUniqueExactLabel(root, destinationSelector)) {
                pendingAccountKind = "USD"
                lastClickedTarget = destinationSelector
            } else if (pendingAccountKind != null) {
                val wantedKind = pendingAccountKind!!
                val options = collectAccountOptionLabels(root, wantedKind)
                val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                // Seleccionar solo si BDV ofrece una única cuenta para esta moneda.
                val selectedOption = options.singleOrNull()
                if (selectedOption != null && clickUniqueExactLabel(root, selectedOption)) {
                    pendingAccountKind = null
                    lastClickedTarget = selectedOption
                    lastActionKey = ""
                    lastActionScreenSignature = ""
                    prefs.edit()
                        .putBoolean(if (wantedKind == "VES") "origin_account_selected" else "destination_account_selected", true)
                        .putString(if (wantedKind == "VES") "selected_origin_account_label" else "selected_destination_account_label", selectedOption)
                        .putString(
                        "last_service_status",
                        if (wantedKind == "VES") "Cuenta origen seleccionada: coincidencia única." else "Cuenta destino seleccionada: coincidencia única."
                    ).apply()
                    Toast.makeText(
                        this,
                        if (wantedKind == "VES") "Cuenta en bolívares seleccionada." else "Cuenta en dólares seleccionada.",
                        Toast.LENGTH_LONG
                    ).show()
                } else if (options.isNotEmpty()) {
                    // Keep the selector state while its options are still open.
                    // Clearing it here would make the next event tap the selector
                    // behind the dialog again instead of waiting for a safe match.
                    val reason = "BDV muestra varias cuentas de esta moneda. No se seleccionó ninguna para evitar elegir una cuenta incorrecta."
                    prefs.edit().putString("last_service_status", reason).apply()
                    if (lastNotice != reason) {
                        lastNotice = reason
                        Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        // Completa únicamente listas cuyos valores exactos fueron escritos
        // por la persona en la configuración. Nunca elige una actividad o destino
        // económico por inferencia ni avanza a la confirmación final.
        if (!FORM_STEP && !unexpectedError && !mechanismClosed) {
            val configuredChoices = listOf(
                "funds_destination" to listOf("Destino de los fondos", "Destino de fondos"),
                "economic_activity" to listOf(
                    "Actividades económicas", "Actividades economicas",
                    "Actividad económica", "Actividad economica"
                )
            )
            fun plain(v: String) = java.text.Normalizer.normalize(v.trim().trimEnd(':').lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("""\p{Mn}+"""), "").replace(Regex("""\s+"""), " ")
            val secondFormVisible = configuredChoices.any { (_, sel) -> sel.any { s0 -> labels.any { plain(it) == plain(s0) } } }
            if (!secondFormVisible && pendingFormChoiceKey == null) completedFormChoices.clear()
            // Si la lista no mostró la opción en 15 s, volver a abrirla.
            if (pendingFormChoiceKey != null && System.currentTimeMillis() - pendingFormChoiceAt > 15000L) {
                pendingFormChoiceKey = null
            }
            val pendingChoice = pendingFormChoiceKey
            if (pendingChoice == null) {
                val choice = configuredChoices.firstOrNull { (key, selectorLabels) ->
                    key !in completedFormChoices &&
                    !prefs.getString(key, "").orEmpty().isBlank() &&
                        selectorLabels.any { selector ->
                            labels.any { plain(it) == plain(selector) }
                        }
                }
                if (choice != null) {
                    val (key, selectorLabels) = choice
                    val configuredValue = prefs.getString(key, "").orEmpty()
                    // Si el campo ya muestra la opción configurada, no reabrir la lista.
                    if (labels.any { plain(it) == plain(configuredValue) }) {
                        completedFormChoices.add(key)
                    } else {
                        val selector = labels.firstOrNull { l -> selectorLabels.any { plain(l) == plain(it) } }
                        if (selector != null && clickUniqueExactLabel(root, selector)) {
                            pendingFormChoiceKey = key
                            pendingFormChoiceAt = System.currentTimeMillis()
                            val fieldName = if (key == "funds_destination") "Destino de los fondos" else "Actividad económica"
                            prefs.edit().putString(
                                "last_service_status",
                                "Lista $fieldName abierta; buscando la opción configurada."
                            ).apply()
                        }
                    }
                }
            } else {
                val configuredValue = prefs.getString(pendingChoice, "").orEmpty().trim()
                val want = plain(configuredValue)
                val exactOption = labels.firstOrNull { plain(it) == want }
                    ?: labels.firstOrNull {
                        // Textos largos pueden salir recortados ("…") en la lista de BDV.
                        val l = plain(it).trimEnd('.', '…', ' ')
                        want.length >= 15 && l.length >= 15 && (want.startsWith(l) || l.startsWith(want))
                    }
                if (configuredValue.isNotBlank() && exactOption == null &&
                    System.currentTimeMillis() - lastChoiceScrollAt > 700L) {
                    // La opción está más abajo en la lista: desplazarla.
                    lastChoiceScrollAt = System.currentTimeMillis()
                    var scroller: AccessibilityNodeInfo? = null
                    fun findScroll(n: AccessibilityNodeInfo?) {
                        if (n == null || scroller != null) return
                        if (n.isScrollable && n.isVisibleToUser) { scroller = n; return }
                        for (i in 0 until n.childCount) findScroll(n.getChild(i))
                    }
                    findScroll(root)
                    val sc = scroller
                    if (sc != null) {
                        if (!choiceScrollBackward) {
                            if (!sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) choiceScrollBackward = true
                        } else if (!sc.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                            choiceScrollBackward = false
                        }
                    }
                }
                if (configuredValue.isNotBlank() && exactOption != null &&
                    clickUniqueExactLabel(root, exactOption)) {
                    choiceScrollBackward = false
                    pendingFormChoiceKey = null
                    completedFormChoices.add(pendingChoice)
                    prefs.edit().putString(
                        "last_service_status",
                        "Opción seleccionada en formulario BDV: $configuredValue."
                    ).apply()
                }
            }
        }

        // Event-driven progression. Ignore dynamic countdown/number labels in
        // the screen signature so a changing timer cannot trigger repeat taps.
        // A disabled button remains eligible on the next content-change event.
        if (!unexpectedError && !mechanismClosed) {
            val hasDivisas = labels.any { it.trim().equals("Divisas", ignoreCase = true) }
            // Compra navigation is handled only by the bottom-strip watcher/OCR.
            // Do not choose a generic "Compra" label from transaction content.
            val hasCompra = labels.any { isCompraLabel(it) }
            val isPurchaseFormScreen = labels.any {
                val label = it.trim().trimEnd(':')
                label.equals("Cuenta a debitar", true) ||
                    label.equals("Cuenta destino", true) ||
                    label.equals("Destino de los fondos", true) ||
                    label.equals("Monto", true) ||
                    label.matches(Regex("""monto\s*\(usd\)""", RegexOption.IGNORE_CASE)) ||
                    label.startsWith("Monto máximo", true)
            }
            // Solo interesa Compra después de abrir Divisas. No se exige ni
            // se pulsa Venta/Retiro: son opciones ajenas al flujo solicitado.
            if (!isPurchaseFormScreen &&
                lastClickedTarget.equals("Divisas", ignoreCase = true) &&
                hasCompra) {
                startCompraEnableWatch(packageName)
            }
            val actionTarget = when {
                !LEGACY_NAVIGATION -> null
                isPurchaseFormScreen -> null
                restartPending && hasDivisas -> "Divisas"
                restartPending -> null
                // Always open Divisas first, even if the accessibility tree already
                // exposes the word Compra elsewhere on the page. Only after the
                // Divisas tap has been dispatched may Compra be selected.
                hasDivisas && !lastClickedTarget.equals("Divisas", ignoreCase = true) -> "Divisas"
                // Compra is deliberately excluded from this generic label path.
                // Only the dedicated bottom-navigation watcher may tap it.
                // Never skip Divisas just because Android exposes only Compra.
                // Wait for OCR to confirm Divisas and dispatch its tap first.
                // Never auto-press a generic Continue control: on an unknown
                // BDV layout it could advance into a financial authorization.
                else -> null
            }
            if (actionTarget != null) {
                val actionKey = "$packageName:${root.windowId}:$actionTarget"
                val screenSignature = labels
                    .map { it.trim().lowercase() }
                    .filter { it.length > 1 && !it.matches(Regex("""[0-9:., ]+""")) }
                    .distinct()
                    .sorted()
                    .joinToString("|")
                if (actionTarget != lastClickedTarget &&
                    (actionKey != lastActionKey || screenSignature != lastActionScreenSignature)) {
                    // Fast path: use the exact, unique accessibility control immediately.
                    // OCR is only a fallback when BDV does not expose a safe clickable node.
                    // This avoids waiting for screenshot throttling before the first menu tap.
                    // Divisas is only accepted from its actual bottom navigation
                    // position. A matching word in history/content is not a menu control.
                    val clicked = if (actionTarget.equals("Divisas", ignoreCase = true)) {
                        tapUniqueVisibleDivisas(root)
                    } else {
                        clickUniqueExactLabel(root, actionTarget)
                    }
                    if (clicked) {
                        lastActionKey = actionKey
                        lastActionScreenSignature = screenSignature
                        if (!actionTarget.equals("Divisas", ignoreCase = true)) {
                            lastClickedTarget = actionTarget
                        }
                        lastNavigationClickAt = System.currentTimeMillis()
                        if (restartPending && actionTarget == "Divisas") {
                            restartPending = false
                        }
                    } else if (actionTarget.equals("Divisas", ignoreCase = true) &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        requestOcrNavigation(packageName)
                    }
                }
            }
        }

        val limitMatch = Regex("""monto\s+m[aá]ximo[^0-9]{0,100}([0-9][0-9.,]*)""")
            .find(joined)
        val flowPrefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (limitMatch != null) {
            val raw = limitMatch.groupValues[1]
            val normalizedAmount = when {
                raw.contains(',') && raw.contains('.') -> if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) raw.replace(".", "").replace(',', '.') else raw.replace(",", "")
                raw.contains(',') -> raw.replace(',', '.')
                else -> raw
            }
            val numericLimit = normalizedAmount.toDoubleOrNull()
            if (numericLimit != null && numericLimit > 0 && numericLimit.isFinite()) {
                flowPrefs.edit()
                    .putString("limit_text", raw)
                    .putString("limit_usd", numericLimit.toString())
                    .apply()
                // El límite se consulta en este segundo formulario. No regresar
                // al formulario inicial ni sustituir el monto elegido por la persona.
                // Solo el aviso explícito "Mecanismo cerrado" reinicia la navegación.
                val requestedAmount = flowPrefs.getString("target_usd", null)?.let { parseBdvNumber(it) }
                val status = if (requestedAmount != null && requestedAmount > numericLimit + 0.000001) {
                    "BDV muestra un máximo de $raw USD y el monto configurado es $requestedAmount USD. No se cambia el monto ni se regresa al formulario; revisa el límite y decide cómo continuar."
                } else {
                    "Máximo vigente de BDV detectado: $raw USD. Se conserva el monto configurado y continúa el flujo."
                }
                prefs.edit().putString("last_service_status", status).apply()
            }
        }

        val amountField = findUniquelyLabelledAmountField(root)
        val amountLabelVisible = labels.any { it.trim().trimEnd(':').equals("monto", true) } ||
            labels.any { it.trim().trimEnd(':').matches(Regex("""monto\s*\(usd\)""", RegexOption.IGNORE_CASE)) }
        if (!amountLabelVisible) lastFilledFieldKey = ""

        // Colocar el monto exacto elegido por la persona, validado contra saldo y límite BDV.
        val retryPending = flowPrefs.getBoolean("limit_retry_pending", false)
        val probeSubmitted = flowPrefs.getBoolean("probe_submitted", false)
        val configuredTarget = flowPrefs.getString("target_usd", null)?.let { parseBdvNumber(it) }
        val newMechanismCycle = flowPrefs.getBoolean("new_limit_required", false)
        // Ruta antigua: solo se calcula si FORM_STEP está apagado (evita el aviso
        // "No puedo verificar el saldo…" repetido en el registro).
        val probeAmount = if (!FORM_STEP) chooseProbeAmount(prefs, configuredTarget, newMechanismCycle) else null
        val targetForThisForm = when {
            // Only the exact amount entered by the user is eligible. The helper
            // verifies fresh balance and current BDV limit without fee assumptions.
            retryPending -> probeAmount
            !probeSubmitted -> probeAmount
            else -> null
        }
        // Account selection and amount entry can be separate BDV screens.
        // Require a uniquely labelled numeric amount field plus exact Continue.
        val hasContinue = labels.any { it.trim().trimEnd(':').equals("Continuar", true) }
        if (!FORM_STEP && amountLabelVisible && hasContinue && amountField != null && targetForThisForm != null) {
            val targetText = BigDecimal.valueOf(targetForThisForm)
                .stripTrailingZeros().toPlainString()
            val inputClass = amountField.inputType and InputType.TYPE_MASK_CLASS
            val numericField = inputClass == InputType.TYPE_CLASS_NUMBER ||
                inputClass == InputType.TYPE_CLASS_PHONE
            val fieldKey = "${packageName}:${amountField.windowId}:${amountField.viewIdResourceName ?: "monto"}:${targetText}"
            // Keep retrying Continue while the amount form remains visible.
            // A failed/disabled click must not be latched just because setText worked.
            if (numericField && !amountField.isPassword) {
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        targetText
                    )
                }
                if (amountField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    lastFilledFieldKey = fieldKey
                    // Continue is used only when the unique, labelled amount field is visible.
                    if (clickUniqueExactLabel(root, "Continuar")) {
                        if (retryPending) {
                            flowPrefs.edit().putBoolean("limit_retry_pending", false)
                                .putBoolean("limit_back_sent", false)
                                .putBoolean("final_amount_submitted", true)
                                .putBoolean("second_opening_cycle", false)
                                .putString("last_probe_amount_usd", targetText).apply()
                            Toast.makeText(this, "Monto seguro calculado con saldo y límite BDV: $targetText USD. Revisa la pantalla siguiente; no se confirma la compra.", Toast.LENGTH_LONG).show()
                        } else {
                            flowPrefs.edit().putBoolean("probe_submitted", true)
                                .putBoolean("new_limit_required", false)
                                .putString("last_probe_amount_usd", targetText).apply()
                            Toast.makeText(this, "Monto inicial enviado para consultar el máximo por operación de BDV.", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        prefs.edit().putString("last_service_status", "Monto $targetText colocado; esperando el botón Continuar de la pantalla de Compra.").apply()
                    }
                }
            }
        }

        val notice = when {
            limitMatch != null ->
                "Límite indicado por BDV: ${limitMatch.groupValues[1]} USD. Usa el límite que aparezca en esta pantalla; no hay un valor fijo."
            "huella" in joined || "biométr" in joined ->
                "Valida la huella directamente en Android."
            "destino de los fondos" in joined ->
                "Formulario de destino de fondos detectado. Revisa los datos."
            else -> ""
        }

        if (notice.isNotBlank() && notice != lastNotice) {
            lastNotice = notice
            Toast.makeText(this, notice, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Invalida todos los datos de saldo y límite de la apertura cerrada.
     * El monto elegido por la persona en la pantalla principal se conserva;
     * la nueva apertura exige volver a leer saldo y límite actuales.
     */
    private fun flowResetForNewLimit(prefs: android.content.SharedPreferences) {
        prefs.edit()
            .remove("limit_text")
            .remove("limit_usd")
            .remove("balance_retry_ceiling_usd")
            .remove("last_probe_amount_usd")
            .putBoolean("balance_rejection_handled", false)
            .putBoolean("probe_submitted", false)
            .putBoolean("limit_retry_pending", false)
            .putBoolean("limit_back_sent", false)
            .putBoolean("final_amount_submitted", false)
            .putBoolean("final_continue_sent", false)
            .putBoolean("origin_account_selected", false)
            .putBoolean("destination_account_selected", false)
            .putBoolean("new_limit_required", true)
            .putBoolean("second_opening_cycle", true)
            .apply()
        pendingAccountKind = null
        pendingFormChoiceKey = null
        lastFilledFieldKey = ""
    }

    /**
     * Detecta el único rótulo visible de Compra y lo pulsa en cuanto está habilitado.
     * Algunas pantallas BDV exponen el texto como hijo no clicable: en ese caso
     * se usa el centro de sus bounds reales mediante gesto de accesibilidad.
     */
    private fun startCompraEnableWatch(expectedPackage: String) {
        // Desactivado: el latido (startHeartbeat) es el único que toca
        // Divisas y Compra. Varios mecanismos tocando a la vez se estorbaban.
        if (!LEGACY_NAVIGATION) return
        if (compraEnableWatchActive) return
        compraEnableWatchActive = true
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        var attempts = 0
        val menuLabels = linkedSetOf<String>()

        // Reintento continuo mientras START siga activo. Nunca cerrar el menú
        // ni reiniciar Divisas por agotar un contador: eso podía dejar el bot
        // atrapado alternando entre abrir y cerrar el submenú.
        fun retryOrRestart(root: AccessibilityNodeInfo, retry: () -> Unit) {
            if (!prefs.getBoolean("automation_active", false)) {
                compraEnableWatchActive = false
                return
            }
            mainHandler.postDelayed({ retry() }, 250L)
        }

        fun inspect() {
            if (!prefs.getBoolean("automation_active", false) ||
                !lastClickedTarget.equals("Divisas", ignoreCase = true)) {
                compraEnableWatchActive = false
                return
            }
            val root = rootInActiveWindow
            if (root == null || !isExpectedBdvWindow(root.packageName?.toString(), expectedPackage)) {
                compraEnableWatchActive = false
                return
            }
            attempts++

            val matches = mutableListOf<AccessibilityNodeInfo>()
            menuLabels.clear()
            fun find(node: AccessibilityNodeInfo?) {
                if (node == null) return
                if (!node.isEditable && node.isVisibleToUser) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    if (text.isNotBlank()) menuLabels.add(text.lowercase(Locale.ROOT).trim())
                    if (desc.isNotBlank()) menuLabels.add(desc.lowercase(Locale.ROOT).trim())
                    if (isCompraLabel(text) || isCompraLabel(desc)) {
                        val bounds = android.graphics.Rect()
                        node.getBoundsInScreen(bounds)
                        val display = Point()
                        @Suppress("DEPRECATION")
                        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(display)
                        // Compra appears in the expanded Divisas bottom sheet, which
                        // starts above the bottom 12% boundary on some BDV layouts.
                        // Restrict to the lower menu region, but not so low that the
                        // actual Compra row inside the sheet is filtered out.
                        if (!bounds.isEmpty && display.y > 0 &&
                            bounds.centerY() >= (display.y * 0.48f).toInt() &&
                            bounds.centerY() <= (display.y * 0.88f).toInt()) {
                            matches.add(node)
                        }
                    }
                }
                for (i in 0 until node.childCount) find(node.getChild(i))
            }
            find(root)

            val unique = matches.distinctBy { node ->
                val bounds = android.graphics.Rect()
                node.getBoundsInScreen(bounds)
                "${bounds.flattenToString()}|${node.text}|${node.contentDescription}"
            }
            // A generic "Compra" word is not enough: require evidence of the
            // actual Divisas submenu (its sibling Venta/Retiro labels). This
            // prevents tapping a purchase/history item elsewhere on the screen.
            val hasVentaSibling = menuLabels.any { it == "venta" || it == "venta de divisas" }
            val hasRetiroSibling = menuLabels.any { it == "retiro" || it == "retiro de divisas" }
            val isDivisasSubmenu = hasVentaSibling && hasRetiroSibling
            val formVisible = run {
                val labels = mutableListOf<String>()
                fun collect(node: AccessibilityNodeInfo?) {
                    if (node == null) return
                    if (!node.isEditable) {
                        node.text?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
                        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
                    }
                    for (i in 0 until node.childCount) collect(node.getChild(i))
                }
                collect(root)
                labels.any {
                    val label = it.trim().trimEnd(':')
                    label.equals("Cuenta a debitar", true) || label.equals("Cuenta destino", true) ||
                        label.equals("Destino de los fondos", true) || label.equals("Monto", true) ||
                        label.startsWith("Monto máximo", true)
                }
            }
            if (formVisible) {
                compraEnableWatchActive = false
                if (lastClickedTarget.equals("Divisas", ignoreCase = true)) {
                    lastClickedTarget = "Compra"
                    lastActionKey = "$expectedPackage:${root.windowId}:Compra"
                    lastActionScreenSignature = "Compra"
                    lastNavigationClickAt = System.currentTimeMillis()
                    prefs.edit().putString("last_service_status", "Compra abierta: formulario de compra detectado.").apply()
                }
                return
            }

            // BDV ignora el clic semántico (ACTION_CLICK) sobre Compra. Se envía
            // un toque real en el centro del rótulo Compra. Las coordenadas del
            // nodo de accesibilidad son de pantalla, las mismas que usa
            // dispatchGesture, así que no hay desfase como con el OCR.
            // Solo se toca cuando el submenú Divisas (Compra/Venta/Retiro) está
            // visible y hay un único Compra en la franja del menú. Se repite cada
            // 1 s hasta que BDV abra el formulario de compra.
            if (unique.size == 1 && isDivisasSubmenu) {
                val tapNode = unique.first()
                val tapBounds = android.graphics.Rect()
                tapNode.getBoundsInScreen(tapBounds)
                if (!tapBounds.isEmpty && tapBounds.width() > 2 && tapBounds.height() > 2) {
                    val now = System.currentTimeMillis()
                    if (now - lastCompraGestureAt >= 1000L) {
                        lastCompraGestureAt = now
                        val path = Path().apply { moveTo(tapBounds.exactCenterX(), tapBounds.exactCenterY()) }
                        val gesture = GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
                            .build()
                        val sent = dispatchGesture(gesture, null, null)
                        prefs.edit().putString(
                            "last_service_status",
                            if (sent) "Toque enviado sobre Compra (intento $attempts); esperando que BDV abra el formulario."
                            else "Android rechazó el toque sobre Compra; se reintentará en 1 s."
                        ).apply()
                    }
                    retryOrRestart(root) { inspect() }
                    return
                }
            }

            // La única acción permitida aquí es Compra. La presencia de
            // Venta/Retiro no forma parte de la condición ni genera clics.
            val compraVisibleInBottomMenu = unique.size == 1 && isDivisasSubmenu
            if (compraVisibleInBottomMenu) {
                val labelNode = unique.first()
                val bounds = android.graphics.Rect()
                labelNode.getBoundsInScreen(bounds)
                if (!bounds.isEmpty && bounds.width() > 2 && bounds.height() > 2) {
                    var candidate: AccessibilityNodeInfo? = labelNode
                    var depth = 0
                    var clickableAncestorFound = false
                    var clickableAncestorEnabled = false
                    var selectorClickResult = false
                    while (candidate != null && depth < 7) {
                        if (candidate.isClickable && candidate.isVisibleToUser) {
                            clickableAncestorFound = true
                            clickableAncestorEnabled = candidate.isEnabled
                            if (candidate.isEnabled) {
                                selectorClickResult = candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            }
                            if (selectorClickResult) {
                                lastClickedTarget = "Compra"
                                lastActionKey = "$expectedPackage:${root.windowId}:Compra"
                                lastActionScreenSignature = "Compra"
                                lastNavigationClickAt = System.currentTimeMillis()
                                compraEnableWatchActive = false
                                prefs.edit().putString("last_service_status", "Clic de accesibilidad ejecutado sobre Compra.").apply()
                                return
                            }
                            break
                        }
                        candidate = candidate.parent
                        depth++
                    }

                    prefs.edit().putString(
                        "last_service_status",
                        "Compra ACTION_CLICK devolvió $selectorClickResult; se seguirá comprobando."
                    ).apply()
                    // If the clickable container is disabled, wait for BDV to enable it.
                    // If no clickable container exists, the visible text itself must be enabled.
                    if ((clickableAncestorFound && !clickableAncestorEnabled) ||
                        (!clickableAncestorFound && !labelNode.isEnabled)) {
                        prefs.edit().putString(
                            "last_service_status",
                            "Compra deshabilitada por BDV; nuevo intento en 0,25 s."
                        ).apply()
                        retryOrRestart(root) { inspect() }
                        return
                    }

                    // Fail closed: if BDV does not expose a semantic clickable
                    // control for the exact Compra label, never tap its coordinates.
                    // Coordinate gestures previously risked activating an adjacent
                    // bottom-navigation item on devices with shifted screen origins.
                    prefs.edit().putString(
                        "last_service_status",
                        "Compra visible pero sin control accesible exacto. No se envía ningún toque; se pausa por seguridad."
                    ).putBoolean("automation_active", false).apply()
                    updateFloatingButton()
                    compraEnableWatchActive = false
                    Toast.makeText(
                        this@BdvAccessibilityService,
                        "Bot pausado: no se pudo identificar el botón exacto de Compra.",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
            }

            if (unique.size > 1) {
                prefs.edit().putString("last_service_status", "BDV muestra varios rótulos Compra; no se pulsa mientras exista ambigüedad. Se seguirá vigilando.").apply()
                retryOrRestart(root) { inspect() }
                return
            }
            // El menú aún no está completamente desplegado: reexaminar pronto.
            prefs.edit().putString(
                "last_service_status",
                "Esperando submenú Divisas con Compra/Venta/Retiro; revisión en 0,5 s."
            ).apply()
            retryOrRestart(root) { inspect() }
        }
        mainHandler.post { inspect() }
    }


    /**
     * Latido continuo del autoclic. Mientras START esté activo, cada 0,7 s mira
     * la pantalla de BDV y:
     *  - si el submenú Divisas (Compra/Venta/Retiro) está abierto, toca Compra
     *    cada 1 s, esté gris o blanca (un toque sobre gris no hace nada, y en
     *    cuanto BDV la vuelve a habilitar el siguiente toque entra);
     *  - si el submenú está cerrado, toca la pestaña Divisas de la barra
     *    inferior (como máximo cada 3 s) para volver a abrirlo;
     *  - si aparece el formulario de compra, deja de navegar para que el resto
     *    del bot llene el monto.
     * No se detiene por sí solo: solo PAUSAR BOT lo apaga.
     */
    private fun startHeartbeat() {
        if (heartbeatActive) return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (MercantilBot.isMercantilMode(prefs)) return
        heartbeatActive = true
        fun tick() {
            if (!prefs.getBoolean("automation_active", false)) {
                heartbeatActive = false
                floatingStartButton?.keepScreenOn = false
                logOverlay?.keepScreenOn = false
                return
            }
            if (floatingStartButton?.keepScreenOn == false) floatingStartButton?.keepScreenOn = true
            if (logOverlay?.keepScreenOn == false) logOverlay?.keepScreenOn = true
            try { heartbeatStep(prefs) } catch (_: Exception) { }
            mainHandler.postDelayed({ tick() }, 500L)
        }
        mainHandler.post { tick() }
    }

    private fun plainText(v: String): String =
        java.text.Normalizer.normalize(v.trim().trimEnd(':').lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "").replace(Regex("""\s+"""), " ").trim()

    private fun parseBdvNumber(raw: String): Double? {
        val r = raw.trim().trimEnd('.', ',')
        val n = when {
            r.contains(',') && r.contains('.') ->
                if (r.lastIndexOf(',') > r.lastIndexOf('.')) r.replace(".", "").replace(',', '.') else r.replace(",", "")
            r.contains(',') -> r.replace(',', '.')
            Regex("""^\d{1,3}(\.\d{3})+$""").matches(r) -> r.replace(".", "")
            else -> r
        }
        return n.toDoubleOrNull()
    }

    private val FUNDS_OPTIONS = listOf(
        "Materia prima", "Sueldos y Salarios", "Pago de Proveedores", "Cancelación de préstamos",
        "Ahorro", "Inventario", "Pago de Servicios", "Honorarios Profesionales",
        "Posición propia del Banco", "Capital de trabajo", "Mobiliario y equipos", "Otros"
    )
    private val ACTIVITY_OPTIONS = listOf(
        "Agricultura, Silvicultura y pesca", "Explotación de minas y canteras", "Industrias Manufactureras",
        "Suministro de electricidad, gas, vapor y aire acondicionado",
        "Suministro de agua; alcantarillado, gestión de desechos y actividades de saneamiento",
        "Construcción",
        "Comercio al por mayor y al por menor; reparación de los vehículos de motor y de las motocicletas",
        "Transporte y almacenamiento", "Alojamiento y servicios de comida", "Información y comunicación",
        "Actividades financieras y de seguros", "Actividades inmobiliarias",
        "Actividades profesionales, científicas y técnicas", "Actividades administrativas y servicios de apoyo",
        "Administración pública y defensa; planes de seguridad social de afiliación obligatoria",
        "Enseñanza", "Servicios sociales y relacionados con la Salud humana",
        "Artes, entretenimiento y recreación", "Otras actividades de servicio",
        "Actividades de los hogares en calidad de empleadores, actividades indiferenciadas de producción de bienes y servicios de los hogares para uso propio",
        "Actividades de organizaciones y órganos extraterritoriales",
        "No aplica (Únicamente para clientes Personas Naturales)"
    )

    /**
     * Llena el formulario de Compra de divisas paso a paso desde el latido
     * (cada 0,5 s). Cada paso se VERIFICA leyendo lo que BDV muestra antes de
     * avanzar, y cada acción tiene un límite de reintentos:
     *  - Cuentas: cualquier cuenta. Bolívares (a debitar) suele venir puesta;
     *    la de dólares (destino) se elige y se comprueba que el campo muestre
     *    esa cuenta. Si en la app se escribieron los últimos 4 dígitos, se
     *    exige esa cuenta; si no, se usa la única/primera cuenta en dólares.
     *  - Monto: el configurado en la app, sin alternar formatos a ciegas.
     *  - Destino de los fondos y Actividad económica: se abre la lista, se
     *    elige la opción exacta (con desplazamiento) y se valida en el campo.
     *  - Continuar: máximo 3 toques por pantalla; si BDV no cambia, el paso
     *    queda bloqueado y el registro dice qué campo falló.
     */
    private fun formStep(root: AccessibilityNodeInfo, prefs: android.content.SharedPreferences) {
        val now = System.currentTimeMillis()
        if (now - lastFormActionAt < 450L) return
        data class L(
            val text: String, val plain: String, val rect: android.graphics.Rect,
            val node: AccessibilityNodeInfo, val win: Int, val value: String
        )
        val ls = mutableListOf<L>()
        fun walk(n: AccessibilityNodeInfo?, win: Int) {
            if (n == null || ls.size > 600) return
            if (n.isVisibleToUser) {
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                if (!n.isEditable) {
                    listOf(n.text?.toString(), n.contentDescription?.toString()).forEach { t ->
                        val s = t?.trim().orEmpty()
                        if (s.isNotBlank()) ls.add(L(s, plainText(s), r, n, win, ""))
                    }
                }
                val h = n.hintText?.toString()?.trim().orEmpty()
                if (h.isNotBlank()) {
                    val v = if (n.isEditable && !n.isPassword && !n.isShowingHintText) n.text?.toString()?.trim().orEmpty() else ""
                    ls.add(L(h, plainText(h), r, n, win, if (plainText(v) == plainText(h)) "" else v))
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), win)
        }
        for (r in bdvRoots(root)) walk(r, r.windowId)
        if (ls.isEmpty()) return
        val joined = ls.joinToString(" ") { it.plain }
        val sig = ls.map { it.plain }
            .filter { it.length > 1 && !it.matches(Regex("""[0-9:., ]+""")) }
            .distinct().sorted().joinToString("|")
        val acctRx = Regex("""\d{4}[\d*•xX ]{4,}\d{3,4}""")
        fun last4(s: String): String =
            acctRx.find(s)?.value?.filter { it.isDigit() }?.takeLast(4).orEmpty()
        fun maskOf(s: String): String = acctRx.find(s)?.value?.replace(" ", "") ?: s

        // Paso bloqueado = corte real: se pausa el bot y el motivo queda fijo arriba
        // del registro. Nada de «la pantalla cambió; desbloqueo» por una lista
        // abierta o la barra inferior: se sigue solo con START.
        fun block(reason: String) {
            if (formBlockReason != reason) {
                formBlockReason = reason
                formBlockSignature = sig
                formBlockScreen = lastScreenName
                BotLog.add(prefs, "⛔ Paso bloqueado: $reason Bot en pausa: corrígelo a mano y toca START para seguir.")
                prefs.edit()
                    .putString("form_block", "⛔ Paso bloqueado: $reason")
                    .putBoolean("automation_active", false)
                    .apply()
                updateFloatingButton()
                Toast.makeText(this, "Paso bloqueado: $reason", Toast.LENGTH_LONG).show()
            }
            lastFormActionAt = now
        }

        // 29-dic AA: espera sin apagar START. Se libera sola cuando BDV cambia de
        // pantalla; mientras tanto no se toca nada (sin bucle de toques).
        if (holdSig.isNotEmpty()) {
            if (sig != holdSig) {
                BotLog.add(prefs, "BDV cambió la pantalla; sigo el flujo (Continuar → huella → destino/actividad).")
                holdSig = ""; holdUntil = 0L; holdRounds = 0
                continueTaps = 0; greyTries = 0; continueSig = ""
            } else if (now < holdUntil || holdRounds >= 3) {
                hbWait(prefs, if (holdRounds >= 3) "BDV no avanza; START sigue activo, espero a que cambie la pantalla (toca Continuar a mano si hace falta)" else "espera corta antes de reintentar Continuar")
                lastFormActionAt = now
                return
            } else {
                holdSig = ""; continueTaps = 0; greyTries = 0; continueSig = ""
            }
        }
        fun hold(reason: String) {
            holdRounds++
            holdSig = sig
            holdUntil = now + 2500L
            BotLog.add(prefs, "⏸ $reason START sigue activo; ${if (holdRounds >= 3) "espero a que BDV cambie la pantalla." else "reintento en 2,5 s (ronda $holdRounds de 3)."}")
            lastFormActionAt = now
        }
        val laterNotice = (joined.contains("operaciones cambiarias") &&
            (joined.contains("mas tarde") || joined.contains("intenta luego") || joined.contains("intente luego"))) ||
            joined.contains("disponibles mas tarde")
        if (laterNotice) {
            if (!laterNoticeLogged) {
                laterNoticeLogged = true
                BotLog.add(prefs, "⚠ Aviso de BDV: «operaciones cambiarias más tarde». No es el monto; cierro el aviso y sigo con Continuar.")
            }
            prefs.edit().putString("last_service_status", "Aviso de BDV: operaciones cambiarias más tarde. Cierro el aviso y sigo.").apply()
            ls.filter { it.plain in listOf("aceptar", "ok", "entendido", "cerrar") && !it.rect.isEmpty }
                .lastOrNull()?.let { smartClick(it.node, it.rect, 2) }
            continueTaps = 0; greyTries = 0; continueSig = ""
            holdSig = ""; holdUntil = 0L
            lastFormActionAt = now + 600L
            return
        }
        laterNoticeLogged = false

        if (formBlockReason.isNotEmpty()) {
            // Solo una pantalla distinta del formulario (p. ej. Pantalla 3 → Pantalla 4) libera el paso.
            if (!(lastScreenName.startsWith("Pantalla") && lastScreenName != formBlockScreen)) {
                hbWait(prefs, "paso bloqueado: $formBlockReason"); return
            }
            BotLog.add(prefs, "BDV pasó de «$formBlockScreen» a «$lastScreenName»; libero el paso.")
            formBlockReason = ""
            formBlockSignature = ""
            formBlockScreen = ""
            prefs.edit().remove("form_block").apply()
            continueTaps = 0
            greyTries = 0
        }

        fun ack(): L? = ls.filter {
            it.plain in listOf("aceptar", "ok", "entendido", "cerrar") && !it.rect.isEmpty
        }.lastOrNull()

        // 1. Mecanismo cerrado: única condición que reinicia el ciclo completo.
        if (joined.contains("mecanismo cerrado")) {
            if (!restartPending) {
                restartPending = true
                flowResetForNewLimit(prefs)
                resetFormState()
                Toast.makeText(this, "Mecanismo cerrado. Reiniciando ciclo para la siguiente apertura.", Toast.LENGTH_LONG).show()
            }
            ack()?.let { smartClick(it.node, it.rect, 2) }
            logStatus(prefs, "Mecanismo cerrado: reiniciando Divisas → Compra.")
            lastFormActionAt = now
            return
        }
        restartPending = false

        // 2. "Ocurrió un error inesperado": cerrar el aviso UNA vez, esperar
        //    2,5 s sin tocar Continuar/Monto y, si se repite 3 veces, bloquear.
        val errorShown = listOf("error inesperado", "error interno", "ocurrio un error")
            .any { joined.contains(it) }
        if (errorShown) {
            if (now < errorCooldownUntil) { lastFormActionAt = now; return }
            errorRepeats++
            continueTaps = 0
            greyTries = 0
            continueSig = ""
            errorCooldownUntil = now + 2500L
            ack()?.let { smartClick(it.node, it.rect, 2) }
            if (errorRepeats >= 3) {
                block("BDV mostró «Ocurrió un error inesperado» $errorRepeats veces seguidas en «$lastFormScreen». Dejo de tocar Continuar y Monto.")
                return
            }
            logStatus(prefs, "BDV mostró un error inesperado (vez $errorRepeats de 3): cierro el aviso y espero 2,5 s sin tocar Continuar.")
            lastFormActionAt = now
            return
        }
        if (now < errorCooldownUntil) { lastFormActionAt = now; return }

        // Máximo por operación que muestra BDV en esta apertura.
        val limitMatch = Regex("""monto maximo[^0-9]{0,120}([0-9][0-9.,]*)""").find(joined)
        val limit = limitMatch?.let { parseBdvNumber(it.groupValues[1]) }?.takeIf { it > 0 }
        if (limit != null) {
            prefs.edit().putString("limit_usd", limit.toString())
                .putString("limit_text", limitMatch!!.groupValues[1]).apply()
        }

        // Texto que BDV muestra en el campo cuyo rótulo es [sel]: el propio
        // valor de la casilla (si el rótulo es su hint) o las líneas justo debajo.
        val labelWords = listOf(
            "cuenta a debitar", "cuenta de origen", "cuenta origen", "cuenta destino", "cuenta de destino",
            "monto", "destino de los fondos", "destino de fondos", "actividad economica", "actividades economicas"
        )
        fun fieldValue(sel: L): String {
            val parts = mutableListOf<String>()
            if (sel.value.isNotBlank()) parts.add(sel.value)
            // "Cuenta destino: 0102****1605" en un solo nodo.
            val own = sel.text.substringAfter(':', "").trim()
            if (own.isNotBlank()) parts.add(own)
            val h = sel.rect.height().coerceAtLeast(24)
            ls.filter { l ->
                l !== sel && l.win == sel.win && !l.rect.isEmpty &&
                    l.rect.top >= sel.rect.top - 4 && l.rect.top <= sel.rect.bottom + h * 3 &&
                    l.rect.right > sel.rect.left - h && l.rect.left < sel.rect.right + h * 8 &&
                    labelWords.none { w -> l.plain == w || l.plain.startsWith("$w ") } &&
                    !l.plain.startsWith("selecciona") && !l.plain.startsWith("seleccione")
            }.sortedBy { it.rect.top }.take(3).forEach { parts.add(it.text) }
            return parts.distinct().joinToString(" · ")
        }
        fun findSel(vararg names: String): L? = ls.firstOrNull { l ->
            names.any { n -> l.plain == n || l.plain.startsWith("$n ") || l.plain.startsWith("$n:") }
        }
        fun openField(sel: L): String {
            if (sel.value.isNotBlank() || sel.node.isEditable) return smartClick(sel.node, sel.rect, 1)
            if (clickUniqueExactLabel(root, sel.text)) return "clic en el campo"
            val r = sel.rect
            return if (!r.isEmpty && sendTap(r.exactCenterX(), r.bottom + r.height().toFloat())) "toque bajo el rótulo" else ""
        }
        fun continueNode(): L? = ls.filter { it.plain == "continuar" && !it.rect.isEmpty }
            .distinctBy { it.rect.flattenToString() }.lastOrNull()
        fun pressContinue(where: String, detail: String): Boolean {
            val c = continueNode() ?: return false
            if (now - lastContinueTapAt < 1200L) { lastFormActionAt = now; return true }
            if (sig == continueSig) continueTaps++ else { continueSig = sig; continueTaps = 1 }
            if (continueTaps > 3) {
                hold("$where: toqué Continuar 3 veces y BDV aún no cambia de ventana (puede estar esperando huella o un aviso).")
                return true
            }
            lastContinueTapAt = now
            val how = smartClick(c.node, c.rect, continueTaps + 1)
            logStatus(prefs, "$where: Continuar (intento $continueTaps de 3, ${how.ifEmpty { "Android rechazó el toque" }}).")
            lastFormActionAt = now
            return true
        }
        lastFormScreen = lastScreenName

        // ---------- Pantalla 3: Destino de los fondos y Actividad económica ----------
        val form3 = joined.contains("destino de los fondos") || joined.contains("actividad economica") ||
            joined.contains("actividades economicas")
        if (form3) {
            val submitted = prefs.getString("last_probe_amount_usd", null)?.toDoubleOrNull()
            if (limit != null && submitted != null && submitted > limit + 0.001) {
                val limpiar = ls.lastOrNull { it.plain == "limpiar" }
                if (limpiar != null) {
                    smartClick(limpiar.node, limpiar.rect, 2)
                    prefs.edit().remove("last_probe_amount_usd").apply()
                    resetFormState()
                    logStatus(prefs, "BDV permite máximo $limit USD y se pidió $submitted. Limpiando para colocar $limit USD.")
                }
                lastFormActionAt = now
                return
            }
            data class F(val key: String, val name: String, val selectors: List<String>, val options: List<String>)
            val fields = listOf(
                F("funds_destination", "Destino de los fondos", listOf("destino de los fondos", "destino de fondos"), FUNDS_OPTIONS),
                F("economic_activity", "Actividad económica", listOf("actividad economica", "actividades economicas"), ACTIVITY_OPTIONS)
            )
            fun same(p: String, o: String): Boolean {
                val pt = p.trimEnd('.', '…', ';', ' ')
                val ot = o.trimEnd('.', '…', ';', ' ')
                return pt == ot || (ot.length >= 12 && pt.length >= 12 && (ot.startsWith(pt) || pt.startsWith(ot)))
            }
            // ¿Hay una lista abierta? (3 o más opciones conocidas visibles)
            val openList = fields.map { f ->
                val op = f.options.map { plainText(it) }
                f to ls.filter { l -> op.any { same(l.plain, it) } }.distinctBy { it.plain }.size
            }.filter { it.second >= 3 }.maxByOrNull { it.second }?.first

            if (openList != null) {
                val wantedRaw = prefs.getString(openList.key, "").orEmpty().trim()
                if (wantedRaw.isBlank()) { block("Falta elegir ${openList.name} en la pantalla principal de la app."); return }
                val w = plainText(wantedRaw)
                val target = ls.filter { same(it.plain, w) && !it.rect.isEmpty }.lastOrNull()
                if (target != null) {
                    // Dar 1,2 s a BDV para cerrar la lista tras el toque anterior.
                    if (pendingFormChoiceKey == openList.key && now - pendingFormChoiceAt < 1200L) {
                        lastFormActionAt = now; return
                    }
                    val pickKey = openList.key + ":pick"
                    val t = (choiceTries[pickKey] ?: 0) + 1
                    choiceTries[pickKey] = t
                    if (t > 3) { block("${openList.name}: toqué «$wantedRaw» 3 veces en la lista y BDV no la seleccionó."); return }
                    // Si la opción ya está marcada y la lista pide confirmar, confirmar.
                    val confirmBtn = ls.lastOrNull { it.plain in listOf("aceptar", "seleccionar", "listo", "ok") && !it.rect.isEmpty }
                    val how = if ((target.node.isChecked || target.node.isSelected) && confirmBtn != null) {
                        "confirmado con ${confirmBtn.text}: " + smartClick(confirmBtn.node, confirmBtn.rect, 2)
                    } else pickListOption(target.node, target.rect, t)
                    pendingFormChoiceKey = openList.key
                    pendingFormChoiceAt = now
                    logStatus(prefs, "${openList.name}: elijo «$wantedRaw» (intento $t de 3, ${how.ifEmpty { "Android rechazó el toque" }}). Verifico que quede en el campo…")
                } else {
                    val s = (choiceScrolls[openList.key] ?: 0) + 1
                    choiceScrolls[openList.key] = s
                    if (s > 14) { block("${openList.name}: no encuentro «$wantedRaw» en la lista aunque la desplacé."); return }
                    // Desplazar el contenedor de la lista (el padre desplazable de una opción visible).
                    val op = openList.options.map { plainText(it) }
                    var scroller: AccessibilityNodeInfo? = null
                    ls.filter { l -> op.any { same(l.plain, it) } }.lastOrNull()?.let { opt ->
                        var p: AccessibilityNodeInfo? = opt.node
                        var d = 0
                        while (p != null && d < 10) { if (p.isScrollable) { scroller = p; break }; p = p.parent; d++ }
                    }
                    val sc = scroller
                    val forward = s <= 7
                    val moved = sc?.performAction(
                        if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    ) ?: false
                    if (!moved) {
                        // Respaldo: deslizar con el dedo dentro de la lista.
                        val any = ls.filter { l -> op.any { same(l.plain, it) } }.lastOrNull()
                        if (any != null) {
                            val x = any.rect.exactCenterX()
                            val y = any.rect.exactCenterY()
                            val path = Path().apply {
                                moveTo(x, y)
                                lineTo(x, if (forward) y - 500f else y + 500f)
                            }
                            dispatchGesture(
                                GestureDescription.Builder()
                                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 250L)).build(),
                                null, null
                            )
                        }
                    }
                    logStatus(prefs, "${openList.name}: busco «$wantedRaw» en la lista (desplazamiento $s).")
                }
                lastFormActionAt = now
                return
            }

            // Lista cerrada: validar cada campo con lo que BDV muestra.
            val report = mutableListOf<String>()
            for (f in fields) {
                val wantedRaw = prefs.getString(f.key, "").orEmpty().trim()
                if (wantedRaw.isBlank()) { block("Falta elegir ${f.name} en la pantalla principal de la app."); return }
                val w = plainText(wantedRaw)
                val sel = findSel(*f.selectors.toTypedArray())
                val value = sel?.let { fieldValue(it) }.orEmpty()
                val ok = if (sel != null) {
                    value.split(" · ").any { same(plainText(it), w) } || sel.plain.contains(w)
                } else ls.any { same(it.plain, w) }
                if (ok) {
                    if (f.key !in verifiedChoices) {
                        verifiedChoices.add(f.key)
                        completedFormChoices.add(f.key)
                        BotLog.add(prefs, "✓ ${f.name} verificado: «$wantedRaw».")
                    }
                    if (pendingFormChoiceKey == f.key) pendingFormChoiceKey = null
                    report.add("${f.name}=✓")
                    continue
                }
                verifiedChoices.remove(f.key)
                if (sel == null) {
                    hbWait(prefs, "no veo el campo ${f.name}")
                    lastFormActionAt = now
                    return
                }
                val t = (choiceTries[f.key] ?: 0) + 1
                choiceTries[f.key] = t
                if (t > 3) {
                    block("${f.name} no muestra «$wantedRaw» tras 3 intentos (el campo muestra «${value.ifBlank { "vacío" }}»).")
                    return
                }
                choiceTries.remove(f.key + ":pick")
                choiceScrolls.remove(f.key)
                val how = openField(sel)
                pendingFormChoiceKey = f.key
                pendingFormChoiceAt = now
                logStatus(prefs, "Abro ${f.name} (intento $t de 3) para elegir «$wantedRaw» (${how.ifEmpty { "sin toque" }}).")
                lastFormActionAt = now
                return
            }
            // Ambos campos verificados: Continuar con límite de 3 toques.
            val fieldErrors = ls.filter {
                it.plain.contains("requerido") || it.plain.contains("obligatorio") || it.plain.contains("invalido")
            }.joinToString("; ") { it.text }
            if (pressContinue(
                    "Pantalla 3 (Destino y Actividad listos)",
                    "Campos: ${report.joinToString(", ")}" + if (fieldErrors.isNotBlank()) ". BDV indica: $fieldErrors" else "."
                )) {
                if (formBlockReason.isEmpty()) {
                    prefs.edit().putBoolean("final_continue_sent", true).putLong("final_continue_at", now).apply()
                }
            } else hbWait(prefs, "no veo Continuar en Pantalla 3")
            lastFormActionAt = now
            return
        }

        // Recibo de compra (después de Destino/Actividad): tocar Continuar.
        if (prefs.getBoolean("final_continue_sent", false) && ls.none { it.plain == "limpiar" }) {
            if (pressContinue("Recibo de compra", "")) prefs.edit().putLong("final_continue_at", now).apply()
            lastFormActionAt = now
            return
        }

        // ---------- Pantallas 1–2: cuentas y monto ----------
        // Sin campos de cuenta en la app: el bot usa la cuenta en Bs que BDV trae
        // por defecto y la cuenta en dólares que encuentre (cualquier cuenta).
        val vesSuffix = ""
        val usdSuffix = ""
        val originSel = findSel("cuenta a debitar", "cuenta de origen", "cuenta origen")
        val destSel = findSel("cuenta destino", "cuenta de destino")
        val originValue = originSel?.let { fieldValue(it) }.orEmpty()
        val destValue = destSel?.let { fieldValue(it) }.orEmpty()
        val originLast4 = last4(originValue)
        val destLast4 = last4(destValue)
        val vesSaldo = Regex("""saldo disponible:?\s*[0-9][0-9.,]*\s*bs""").containsMatchIn(joined)
        val originOk = originSel == null ||
            (originLast4.isNotEmpty() && (vesSuffix.isEmpty() || originLast4 == vesSuffix)) ||
            (originLast4.isEmpty() && vesSuffix.isEmpty() && vesSaldo)
        val destPlain = plainText(destValue)
        val destOk = destSel == null || (
            destLast4.isNotEmpty() && destLast4 != originLast4 &&
                (usdSuffix.isEmpty() || destLast4 == usdSuffix) &&
                (pickedDestLast4.isEmpty() || usdSuffix.isNotEmpty() || destLast4 == pickedDestLast4)
            ) || (
            destLast4.isEmpty() && usdSuffix.isEmpty() &&
                (destPlain.contains("usd") || destPlain.contains("dolar") || destPlain.contains("$"))
            )

        // Lista de cuentas abierta: elegir y luego VERIFICAR en el campo.
        val kind = pendingAccountKind
        if (kind != null && now - accountListOpenedAt < 6000L) {
            val otherLast4 = if (kind == "USD") originLast4 else destLast4
            val accounts = ls.filter { acctRx.containsMatchIn(it.text) && !it.rect.isEmpty }
                .groupBy { last4(it.text) }.mapNotNull { (_, v) -> v.lastOrNull() }
                .filter { otherLast4.isEmpty() || last4(it.text) != otherLast4 }
            val byCurrency = accounts.filter {
                val p = it.plain
                if (kind == "USD") p.contains("usd") || p.contains("dolar") || p.contains("$") || p.contains("moneda extranjera")
                else p.contains("bs") || p.contains("bolivar") || p.contains("corriente") || p.contains("ahorro")
            }
            val cands = if (byCurrency.isNotEmpty()) byCurrency else accounts
            val suffix = if (kind == "VES") vesSuffix else usdSuffix
            val pick = if (suffix.isNotEmpty()) cands.firstOrNull { last4(it.text) == suffix } else cands.firstOrNull()
            val fieldName = if (kind == "VES") "Cuenta a debitar (Bs)" else "Cuenta destino (USD)"
            if (pick != null) {
                val how = smartClick(pick.node, pick.rect, 2)
                if (kind == "VES") pickedOriginLast4 = last4(pick.text) else pickedDestLast4 = last4(pick.text)
                logStatus(prefs, "$fieldName: elijo ${maskOf(pick.text)} ($how). Verificando el campo…")
                pendingAccountKind = null
            } else if (cands.isNotEmpty() && suffix.isNotEmpty() && now - accountListOpenedAt > 2500L) {
                block("$fieldName: ninguna cuenta visible termina en $suffix (veo: ${cands.joinToString { "••" + last4(it.text) }}).")
                return
            } else {
                hbWait(prefs, "esperando la lista de cuentas")
            }
            lastFormActionAt = now
            return
        }
        pendingAccountKind = null

        if (!originOk && originSel != null) {
            originTries++
            if (originTries > 3) {
                block("Cuenta a debitar no muestra la cuenta en bolívares${if (vesSuffix.isNotEmpty()) " ••$vesSuffix" else ""} tras 3 intentos (campo: «${originValue.ifBlank { "vacío" }}»).")
                return
            }
            val how = openField(originSel)
            pendingAccountKind = "VES"
            accountListOpenedAt = now
            logStatus(prefs, "Abro Cuenta a debitar (intento $originTries de 3, ${how.ifEmpty { "sin toque" }}).")
            lastFormActionAt = now
            return
        }
        if (!destOk && destSel != null) {
            destTries++
            if (destTries > 3) {
                block("Cuenta destino (USD) no quedó seleccionada: el campo muestra «${destValue.ifBlank { "vacío" }}»${if (usdSuffix.isNotEmpty()) " y se esperaba ••$usdSuffix" else ""}.")
                return
            }
            val how = openField(destSel)
            pendingAccountKind = "USD"
            accountListOpenedAt = now
            logStatus(prefs, "Abro Cuenta destino en dólares (intento $destTries de 3, ${how.ifEmpty { "sin toque" }}).")
            lastFormActionAt = now
            return
        }
        if (destSel != null && !prefs.getBoolean("destination_account_selected", false)) {
            prefs.edit().putBoolean("origin_account_selected", true)
                .putBoolean("destination_account_selected", true)
                .putString("selected_destination_account_label", maskOf(destValue)).apply()
            BotLog.add(prefs, "✓ Cuentas verificadas: debitar ${if (originLast4.isNotEmpty()) "••$originLast4" else "(por defecto)"}, destino ••$destLast4.")
        }
        val accountsDetail = "Cuentas: debitar ${if (originLast4.isNotEmpty()) "••$originLast4" else "por defecto"}, destino ${if (destLast4.isNotEmpty()) "••$destLast4" else "—"}."

        // Casilla Monto.
        val amountLabelVisible = ls.any { it.plain == "monto" || it.plain.startsWith("monto (") || it.plain.startsWith("monto:") }
        var amountField: AccessibilityNodeInfo? = null
        for (r in bdvRoots(root)) { amountField = findUniquelyLabelledAmountField(r); if (amountField != null) break }
        if (amountField == null) {
            val editables = mutableListOf<AccessibilityNodeInfo>()
            fun ed(n: AccessibilityNodeInfo?) {
                if (n == null) return
                if (n.isEditable && n.isVisibleToUser && !n.isPassword) editables.add(n)
                for (i in 0 until n.childCount) ed(n.getChild(i))
            }
            for (r in bdvRoots(root)) ed(r)
            amountField = editables.firstOrNull { plainText(it.hintText?.toString().orEmpty()).startsWith("monto") }
                ?: editables.filter { e ->
                    val t = e.text?.toString().orEmpty()
                    val h = plainText(e.hintText?.toString().orEmpty())
                    !acctRx.containsMatchIn(t) && !h.startsWith("cuenta") && !h.startsWith("destino") && !h.startsWith("actividad")
                }.let { c ->
                    c.firstOrNull { (it.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER } ?: c.singleOrNull()
                }
        }
        if (amountField == null) {
            if (amountLabelVisible) {
                hbWait(prefs, "veo el rótulo Monto pero Android no expone la casilla")
                lastFormActionAt = now
                return
            }
            // Pantalla 1 (solo cuentas, ya verificadas): Continuar.
            if (!pressContinue("Pantalla 1 (cuentas verificadas)", accountsDetail)) hbWait(prefs, "no veo Continuar en Pantalla 1")
            lastFormActionAt = now
            return
        }
        val field: AccessibilityNodeInfo = amountField ?: return
        val configured = prefs.getString("target_usd", null)?.let { parseBdvNumber(it) }?.takeIf { it > 0 }
        if (configured == null) {
            block("Escribe el monto en USD en «Monto a comprar» de la pantalla principal.")
            return
        }
        val knownLimit = prefs.getString("limit_usd", null)?.toDoubleOrNull()?.takeIf { it > 0 }
        val target = if (knownLimit != null && knownLimit < configured) knownLimit else configured
        val targetTxt = String.format(Locale.US, "%.2f", target).replace('.', ',')

        // Lectura de lo que hay en la casilla: vacío, hint ("Monto máximo
        // 500.00 USD") o 0 cuentan como vacío y se respeta el monto configurado.
        val rawCur = field.text?.toString()?.trim().orEmpty()
        val hint = field.hintText?.toString()?.trim().orEmpty()
        val current = if (field.isShowingHintText || rawCur.isBlank() || rawCur == hint ||
            plainText(rawCur).contains("maximo")) null
        else Regex("""[0-9][0-9.,]*""").find(rawCur)?.value?.let { parseBdvNumber(it) }?.takeIf { it > 0.0001 }

        // 29-dic AE: el monto ya se verificó y se tocó Continuar: si la casilla se lee vacía
        // es porque BDV está procesando / abriendo la huella. No reescribir ni detener.
        if (current == null && amountLoggedKey == targetTxt && now - lastContinueTapAt < 5000L) {
            hbWait(prefs, "BDV procesa Continuar (monto $targetTxt USD ya puesto); no reescribo")
            lastFormActionAt = now
            return
        }
        if (current == null || kotlin.math.abs(current - target) > 0.001) {
            // Dar a BDV ~0,7 s para aplicar su máscara antes de releer.
            if (amountWrites > 0 && now - lastAmountWriteAt < 700L) { lastFormActionAt = now; return }
            if (amountWrites >= 4) {
                // 29-dic AE: no apagar START por el monto; esperar y volver a intentar.
                amountWrites = 0
                hold("Monto: escribí $targetTxt USD 4 veces y la casilla muestra «${rawCur.ifBlank { "vacío" }}».")
                return
            }
            // Aprender el formato de la casilla con lo que quedó escrito:
            //   1 = "15,00"   0 = "1500" (máscara de derecha a izquierda)   2 = "15"
            if (amountWrites > 0) {
                amountFormat = when {
                    current != null && kotlin.math.abs(current - target * 100) < 0.01 -> 2
                    current != null && kotlin.math.abs(current - target / 100) < 0.0001 -> 0
                    else -> when (amountFormat) { 1 -> 0; 0 -> 2; else -> 1 }
                }
            }
            if (amountFormat < 0) amountFormat = 1
            val cents = String.format(Locale.US, "%.2f", target)
            val text = when (amountFormat) {
                0 -> cents.replace(".", "")
                2 -> BigDecimal.valueOf(target).stripTrailingZeros().toPlainString()
                else -> cents.replace('.', ',')
            }
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            var how = "escrito"
            if (amountWrites == 3 || !field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                // Respaldo: borrar y pegar.
                val clear = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                }
                field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clear)
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("monto", text))
                field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                how = "pegado"
            }
            amountWrites++
            lastAmountWriteAt = now
            // El registro siempre muestra el monto configurado, no el formato interno.
            logStatus(prefs, "Monto: $targetTxt USD $how en la casilla (intento $amountWrites de 4).")
            lastFormActionAt = now
            return
        }
        if (amountLoggedKey != targetTxt) {
            amountLoggedKey = targetTxt
            BotLog.add(prefs, "✓ Monto verificado en la casilla: $targetTxt USD.")
        }

        // Monto correcto. Continuar en gris → confirmar con ✓ (máx. 3).
        val c = continueNode()
        if (c == null) { hbWait(prefs, "no veo Continuar en Pantalla 2"); lastFormActionAt = now; return }
        if (!nodeEnabled(c.node)) {
            greyTries++
            if (greyTries > 3) {
                // 29-dic AA: el monto ya está verificado en la casilla; no se culpa al
                // monto ni se apaga START. Se prueba Continuar y se espera a BDV.
                val how = smartClick(c.node, c.rect, 2)
                hold("Continuar sigue gris tras 3 ✓ con $targetTxt USD ya verificado (no es el monto). Toqué Continuar igual (${how.ifEmpty { "sin respuesta" }}).")
                return
            }
            val fr = android.graphics.Rect()
            field.getBoundsInScreen(fr)
            if (!fr.isEmpty) sendTap(fr.exactCenterX(), fr.exactCenterY())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            logStatus(prefs, "Continuar en gris: confirmo el monto con ✓ (intento $greyTries de 3).")
            lastFormActionAt = now + 400L
            return
        }
        greyTries = 0
        if (pressContinue("Pantalla 2 (monto $targetTxt USD)", "$accountsDetail Casilla Monto: «$rawCur».")) {
            prefs.edit()
                .putString("last_probe_amount_usd", target.toString())
                .putBoolean("probe_submitted", true)
                .apply()
        }
        lastFormActionAt = now
    }

    // ===================== utilidades del motor BDV =====================

    /** Registra un estado; si se repite, el registro lo agrupa como (xN). */
    private fun logStatus(prefs: android.content.SharedPreferences, msg: String) {
        if (prefs.getString("last_service_status", "") == msg) BotLog.add(prefs, msg)
        else prefs.edit().putString("last_service_status", msg).apply()
    }

    /** Ventanas de BDV (principal + listas/diálogos emergentes del mismo paquete). */
    private fun bdvRoots(primary: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val pkg = primary.packageName?.toString().orEmpty()
        val out = mutableListOf(primary)
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == pkg && r.windowId != primary.windowId) out.add(r)
            }
        } catch (_: Exception) { }
        return out
    }

    /** ¿Está visible el diálogo biométrico de Android (com.android.systemui)? Solo lee rótulos públicos. */
    private fun biometricOnScreen(): Boolean {
        try {
            for (w in windows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (!isBiometricPackage(pkg)) continue
                // Ignorar la barra de estado / notificaciones (ventanas pequeñas arriba):
                // el diálogo de huella ocupa buena parte de la pantalla.
                val wb = android.graphics.Rect(); w.getBoundsInScreen(wb)
                if (wb.height() < resources.displayMetrics.heightPixels / 5) continue
                val sb = StringBuilder()
                fun c(n: AccessibilityNodeInfo?, depth: Int) {
                    if (n == null || depth > 14 || sb.length > 2000) return
                    n.text?.let { sb.append(it).append(' ') }
                    n.contentDescription?.let { sb.append(it).append(' ') }
                    for (i in 0 until n.childCount) c(n.getChild(i), depth + 1)
                }
                c(r, 0)
                val t = plainText(sb.toString())
                if (listOf("huella", "biometr", "fingerprint", "sensor de", "touch the sensor", "autenticacion").any { t.contains(it) }) return true
            }
        } catch (_: Exception) { }
        return false
    }

    /** Habilitado = el propio nodo y su contenedor clicable más cercano. */
    private fun nodeEnabled(node: AccessibilityNodeInfo): Boolean {
        if (!node.isEnabled) return false
        var p: AccessibilityNodeInfo? = node
        var d = 0
        while (p != null && d < 6) {
            if (p.isClickable) return p.isEnabled
            p = p.parent
            d++
        }
        return true
    }

    /**
     * Clic robusto: ACTION_CLICK en el nodo → si devuelve false, en el
     * contenedor padre clicable → si falla, toque por coordenadas del Rect
     * visible. En intentos pares empieza por el toque real (BDV a veces
     * acepta ACTION_CLICK sin reaccionar). Devuelve cómo se hizo o "".
     */
    private fun smartClick(node: AccessibilityNodeInfo?, rect: android.graphics.Rect, attempt: Int): String {
        fun semantic(): String {
            if (node == null) return ""
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "ACTION_CLICK"
            var p = node.parent
            var d = 0
            while (p != null && d < 6) {
                if (p.isClickable && p.isVisibleToUser) {
                    return if (p.isEnabled && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "clic en contenedor" else ""
                }
                p = p.parent
                d++
            }
            return ""
        }
        fun gesture(): String =
            if (!rect.isEmpty && sendTap(rect.exactCenterX(), rect.exactCenterY())) "toque por coordenadas" else ""
        return if (attempt % 2 == 1) semantic().ifEmpty { gesture() } else gesture().ifEmpty { semantic() }
    }

    /** Borra todo el estado del paso del formulario (reintentos, bloqueos, verificaciones). */
    private fun resetFormState() {
        formBlockReason = ""; formBlockSignature = ""; formBlockScreen = ""
        continueSig = ""; continueTaps = 0; lastContinueTapAt = 0L
        errorCooldownUntil = 0L; errorRepeats = 0
        amountWrites = 0; amountFormat = -1; lastAmountWriteAt = 0L; amountLoggedKey = ""
        greyTries = 0; continueGreyTries = 0; amountFormatAttempt = 0
        originTries = 0; destTries = 0; accountListOpenedAt = 0L
        pickedOriginLast4 = ""; pickedDestLast4 = ""
        choiceTries.clear(); choiceScrolls.clear(); verifiedChoices.clear()
        completedFormChoices.clear()
        pendingAccountKind = null; pendingFormChoiceKey = null
        bothAccountsSeenAt = 0L; lastFormActionAt = 0L
        choiceScrollBackward = false
    }

    /** Reinicia el ciclo completo: START/PAUSAR, atrás, otra app, inicio o pantalla bloqueada. */
    private fun resetFlowState(prefs: android.content.SharedPreferences, reason: String?) {
        resetNavigationCycle()
        resetFormState()
        compraAttempts = 0
        lastScreenName = ""
        lastCompraGestureAt = 0L
        lastDivisasGestureAt = 0L
        lastNoticeTapAt = 0L
        hbWaitReason = ""
        hbWaitLogged = ""
        biometricVisible = false
        compraGreyLogged = false
        lastGreyTapAt = 0L
        prefs.edit().putBoolean("final_continue_sent", false)
            .remove("final_continue_at")
            .putBoolean("origin_account_selected", false)
            .putBoolean("destination_account_selected", false)
            .apply()
        if (!reason.isNullOrBlank()) BotLog.add(prefs, reason)
    }

    private fun isLauncherPackage(pkg: String): Boolean {
        if (pkg.contains("miui.home", true) || pkg.contains("launcher", true)) return true
        return try {
            val home = packageManager.resolveActivity(
                android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME), 0
            )?.activityInfo?.packageName
            home != null && home == pkg
        } catch (_: Exception) { false }
    }


    private fun findAllByExactText(root: AccessibilityNodeInfo?, label: String): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        val want = plainText(label)
        fun w(n: AccessibilityNodeInfo?) {
            if (n == null || out.size > 10) return
            val t = n.text?.toString() ?: n.contentDescription?.toString()
            if (t != null && plainText(t) == want && n.isVisibleToUser) out.add(n)
            for (i in 0 until n.childCount) w(n.getChild(i))
        }
        w(root)
        return out
    }

    private fun sendTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /**
     * Un paso del autoclic continuo (cada 0,5 s mientras START esté activo):
     *  1. Si aparece el formulario de compra, deja que el resto del bot lo llene.
     *  2. Si BDV muestra un aviso con un único "Aceptar", lo cierra con un toque real.
     *  3. Si el submenú Divisas (Compra/Venta/Retiro) está abierto, toca Compra
     *     (gris o blanca, da igual: cuando BDV la habilite, el toque entra).
     *  4. Si el submenú está cerrado, vuelve a tocar Divisas en la barra inferior.
     * Repite sin límite de ciclos. Solo PAUSAR BOT lo detiene.
     */
    /** Anota en el registro por qué el latido está esperando (si dura más de 3 s). */
    private fun hbWait(prefs: android.content.SharedPreferences, reason: String) {
        val now = System.currentTimeMillis()
        if (reason != hbWaitReason) { hbWaitReason = reason; hbWaitSince = now }
        if (now - hbWaitSince >= 3000L && hbWaitLogged != reason) {
            hbWaitLogged = reason
            BotLog.add(prefs, "⏸ Ciclo $heartbeatCycles esperando: $reason")
        }
    }

    private fun hbTapped() {
        hbLastTapAt = System.currentTimeMillis()
        hbWaitReason = ""
        hbWaitLogged = ""
    }

    /**
     * Compara el monto configurado (USD × tasa, + 0,5 % si aplica) con el saldo
     * en Bs leído de BDV. Si no alcanza: muestra "Saldo no disponible", deja de
     * tocar Compra y pausa el bot. Devuelve true si detuvo el bot.
     */
    private fun stopIfNoFunds(prefs: android.content.SharedPreferences, screenBalanceVes: Double?): Boolean {
        val requested = prefs.getString("target_usd", null)?.let { parseBdvNumber(it) }?.takeIf { it > 0 } ?: return false
        val rate = (prefs.getString("bot_rate", null) ?: prefs.getString("bcv_rate", null))
            ?.toDoubleOrNull()?.takeIf { it > 0 } ?: return false
        val balance = screenBalanceVes ?: prefs.getString("visible_balance_ves", null)?.let { label ->
            Regex("""([0-9][0-9.,]*)""").find(label)?.groupValues?.get(1)?.let { parseBdvNumber(it) }
        } ?: return false
        val fee = prefs.getBoolean("commission_enabled", true)
        val required = requested * rate * (if (fee) 1.005 else 1.0)
        if (balance + 0.005 >= required) {
            if (prefs.contains("funds_block")) prefs.edit().remove("funds_block").apply()
            return false
        }
        // 29-dic AF: el saldo leído puede ser de otra cuenta o una lectura OCR parcial
        // (ej. Bs. 28,00 con saldo real suficiente). Ya NO se apaga START ni se deja
        // de tocar Compra: solo se anota un aviso una vez. El banco decide si alcanza.
        val msg = String.format(
            Locale("es", "VE"),
            "ℹ Aviso (no detiene): leí Bs. %,.2f y %s USD necesitan Bs. %,.2f%s. Sigo; BDV decide si alcanza.",
            balance,
            if (requested % 1.0 == 0.0) requested.toLong().toString() else String.format(Locale("es", "VE"), "%.2f", requested),
            required, if (fee) " (con 0,5 %)" else ""
        )
        if (prefs.contains("funds_block")) prefs.edit().remove("funds_block").apply()
        if (lastFundsNotice != msg) {
            lastFundsNotice = msg
            BotLog.add(prefs, msg)
        }
        return false
    }
    private var lastFundsNotice: String = ""

    private fun heartbeatStep(prefs: android.content.SharedPreferences) {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        if (!power.isInteractive || keyguard.isKeyguardLocked) {
            if (!leftBdvReset) {
                leftBdvReset = true
                resetFlowState(prefs, "Pantalla apagada o bloqueada: ciclo reiniciado. Seguirá al volver a BDV.")
            }
            hbWait(prefs, "pantalla apagada o bloqueada"); return
        }
        val expected = prefs.getString("bdv_package", "").orEmpty().ifBlank { lastBdvPackage }
        if (expected.isBlank()) { hbWait(prefs, "no sé cuál es la app BDV (ábrela desde Iniciar asistente)"); return }

        // Diálogo biométrico de Android (com.android.systemui): no tocar nada
        // mientras esté visible; la persona pone la huella.
        val activeSecPkg = try { rootInActiveWindow?.packageName?.toString().orEmpty() } catch (_: Exception) { "" }
        val securityFront = listOf("securitycore", "securitycenter", "biometric", "fingerprint")
            .any { activeSecPkg.contains(it, ignoreCase = true) }
        if (biometricOnScreen() || securityFront) {
            if (!biometricVisible) {
                biometricVisible = true
                BotLog.add(prefs, "🔒 Huella / seguridad de MIUI (${activeSecPkg.ifBlank { "diálogo" }}): espero tu huella. START sigue activo.")
            }
            hbWait(prefs, "huella en pantalla")
            return
        }
        if (biometricVisible) {
            biometricVisible = false
            continueTaps = 0
            greyTries = 0
            continueSig = ""
            holdSig = ""; holdUntil = 0L; holdRounds = 0
            lastFormActionAt = System.currentTimeMillis() + 300L
            BotLog.add(prefs, "Huella resuelta; el bot continúa.")
        }

        val active = rootInActiveWindow
        val root = when {
            active == null -> try {
                windows.asSequence().mapNotNull { it.root }
                    .firstOrNull { it.packageName?.toString() == expected }
            } catch (_: Exception) { null }
            active.packageName?.toString() == expected -> active
            else -> null
        }
        if (root == null) {
            hbWait(prefs, "BDV no está al frente (ventana: ${active?.packageName ?: "ninguna"})")
            return
        }
        leftBdvReset = false

        data class Item(val text: String, val rect: android.graphics.Rect, val node: AccessibilityNodeInfo)
        val items = mutableListOf<Item>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || items.size > 500) return
            if (!n.isEditable && n.isVisibleToUser) {
                val r = android.graphics.Rect()
                n.getBoundsInScreen(r)
                n.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { items.add(Item(it, r, n)) }
                n.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { items.add(Item(it, r, n)) }
            }
            if (n.isVisibleToUser) {
                n.hintText?.toString()?.trim()?.trimEnd(':')?.trim()?.takeIf { it.isNotBlank() }?.let {
                    val r = android.graphics.Rect(); n.getBoundsInScreen(r); items.add(Item(it, r, n))
                }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        // Evento vacío de accesibilidad (BDV redibujando): no sacar conclusiones.
        if (items.isEmpty()) { hbWait(prefs, "BDV redibujando la pantalla"); return }
        val lower = items.map { it.text.lowercase(Locale.ROOT).trimEnd(':').trim() }
        val joined = lower.joinToString(" ")
        val pj = plainText(joined)

        // Saldo en Bs visible en esta pantalla (Inicio o formulario: "Saldo disponible: Bs. X").
        // Solo montos marcados como Bs (nunca el saldo de la cuenta en USD).
        val screenVes = Regex("""(?i)saldo disponible:?\s*(?:bs\.?\s*([0-9][0-9.,]*)|([0-9][0-9.,]*)\s*bs)""")
            .find(items.joinToString(" ") { it.text })?.let { m ->
                m.groupValues[1].ifBlank { m.groupValues[2] }.let { parseBdvNumber(it) }
            }
            // Antes se tomaba cualquier "Bs. X" suelto como saldo; tras el monto y
            // la huella ese número es el equivalente/total de la compra y el bot se
            // detenía por "saldo no disponible". Solo vale el rótulo "Saldo disponible".
        if (!prefs.getBoolean("final_continue_sent", false) && stopIfNoFunds(prefs, screenVes)) return

        // Registrar cada pantalla nueva que muestra BDV.
        val screenName = when {
            pj.contains("mecanismo cerrado") -> "Aviso: Mecanismo cerrado"
            pj.contains("error inesperado") || pj.contains("error interno") || pj.contains("ocurrio un error") -> "Aviso: error de BDV"
            !pj.contains("destino de los fondos") && !pj.contains("actividad economica") &&
                pj.contains("operaciones cambiarias") && (pj.contains("mas tarde") || pj.contains("intenta luego")) -> "Aviso: operaciones más tarde"
            lower.any { it == "confirmar" || it == "confirmar compra" } -> "Pantalla 4: confirmar compra"
            pj.contains("destino de los fondos") || pj.contains("actividad economica") || pj.contains("actividades economicas") -> "Pantalla 3: destino y actividad"
            lower.any { it == "monto" || it.startsWith("monto (") } -> "Pantalla 2: cuentas y monto"
            pj.contains("cuenta a debitar") || pj.contains("cuenta destino") -> "Pantalla 1: elegir cuentas"
            pj.contains("saldo disponible") && lower.any { it == "continuar" } -> "Pantalla de compra (cuentas/monto)"
            lower.contains("venta") && lower.contains("retiro") -> "Submenú de Divisas abierto"
            pj.contains("comprobante") || pj.contains("exitos") -> "Comprobante / resultado"
            lower.any { plainText(it).startsWith("divisas") } -> "Inicio o barra inferior de BDV"
            else -> "Sin reconocer"
        }
        if (screenName != lastScreenName) {
            // Volver atrás desde el formulario al menú: reiniciar el paso.
            val leftForm = lastScreenName.startsWith("Pantalla") &&
                (screenName.startsWith("Submenú") || screenName.startsWith("Inicio"))
            lastScreenName = screenName
            if (screenName.startsWith("Aviso")) lastAvisoAt = System.currentTimeMillis()
            if (screenName != "Sin reconocer") unknownSince = 0L
            if (screenName.startsWith("Inicio") || screenName.startsWith("Submenú") || screenName.startsWith("Pantalla")) navBackPresses = 0
            BotLog.add(prefs, "📱 $screenName")
            if (leftForm && !prefs.getBoolean("final_continue_sent", false)) {
                resetFormState()
                BotLog.add(prefs, "Saliste del formulario: reinicio el paso y vuelvo a Divisas → Compra.")
            }
        }
        // De vuelta en Inicio: limpiar cualquier estado de huella que quedara pegado.
        if (screenName.startsWith("Inicio") &&
            (prefs.getBoolean("biometric_prompt_pending", false) || biometricVisible)) {
            biometricVisible = false
            prefs.edit().putBoolean("biometric_prompt_pending", false)
                .remove("biometric_origin_signature").apply()
            BotLog.add(prefs, "Inicio de BDV: estado de huella limpiado.")
        }
        // BDV volvió al inicio/submenú tras el último Continuar: empezar de nuevo.
        if ((screenName.startsWith("Submenú") || screenName.startsWith("Inicio")) &&
            prefs.getBoolean("final_continue_sent", false) &&
            System.currentTimeMillis() - prefs.getLong("final_continue_at", 0L) > 4000L) {
            prefs.edit().putBoolean("final_continue_sent", false).apply()
            resetFormState()
            BotLog.add(prefs, "BDV regresó al inicio; reinicio el ciclo Divisas → Compra.")
        }

        // Compra terminada: detener para no comprar dos veces.
        if (prefs.getBoolean("final_continue_sent", false) &&
            listOf("exitos", "comprobante", "operación realizada", "operacion realizada", "procesada con éxito", "compra realizada")
                .any { joined.contains(it) }) {
            prefs.edit().putBoolean("automation_active", false)
                .putBoolean("final_continue_sent", false)
                .putString("last_service_status", "Compra realizada. Bot detenido.").apply()
            updateFloatingButton()
            Toast.makeText(this, "Compra realizada. Bot detenido.", Toast.LENGTH_LONG).show()
            return
        }

        // Pantalla final: Confirmar la compra (después de Destino/Actividad).
        if (prefs.getBoolean("final_continue_sent", false) && !screenName.startsWith("Aviso")) {
            val confirm = items.filter {
                val t = plainText(it.text).trimEnd('.', ' ')
                (t == "confirmar" || t == "confirmar compra") && !it.rect.isEmpty
            }.distinctBy { it.rect.flattenToString() }
            if (confirm.isNotEmpty()) {
                val nowC = System.currentTimeMillis()
                if (nowC - lastConfirmTapAt >= 3000L) {
                    lastConfirmTapAt = nowC
                    val r = confirm.last().rect
                    if (sendTap(r.exactCenterX(), r.exactCenterY())) {
                        prefs.edit().putLong("final_continue_at", nowC)
                            .putString("last_service_status", "Pantalla de confirmación: tocando Confirmar.").apply()
                    }
                }
                return
            }
            val receiptContinue = items.filter {
                plainText(it.text) == "continuar" && !it.rect.isEmpty
            }.distinctBy { it.rect.flattenToString() }
            val hasLimpiar = items.any { plainText(it.text) == "limpiar" }
            if (receiptContinue.isNotEmpty() && !hasLimpiar) {
                val nowC = System.currentTimeMillis()
                if (nowC - lastConfirmTapAt >= 3000L) {
                    lastConfirmTapAt = nowC
                    val r = receiptContinue.last().rect
                    if (sendTap(r.exactCenterX(), r.exactCenterY())) {
                        prefs.edit().putLong("final_continue_at", nowC)
                            .putString("last_service_status", "Recibo de compra: tocando Continuar.").apply()
                    }
                }
                return
            }
        }

        val formVisible = lower.any {
            it == "monto" || it == "cuenta a debitar" || it == "cuenta destino" ||
                it == "destino de los fondos" || it.startsWith("monto máximo") ||
                it.startsWith("actividad economica") || it.startsWith("actividad económica") ||
                it.matches(Regex("""monto\s*\(usd\)"""))
        } ||
            screenName.startsWith("Pantalla") ||
            pj.contains("cuenta a debitar") || pj.contains("cuenta destino") ||
            pj.contains("destino de los fondos") || pj.contains("actividad economica") ||
            lower.any { it == "limpiar" } ||
            (pj.contains("saldo disponible") && lower.any { it == "continuar" }) ||
            lower.any { it.startsWith("monto inferior") || it.startsWith("debes introducir un monto") } ||
            // Un error dentro del formulario sigue siendo parte del formulario.
            (screenName == "Aviso: error de BDV" && lastFormActionAt > 0L) ||
            // Pantalla desconocida justo después de tocar algo del formulario.
            (screenName == "Sin reconocer" && lastFormActionAt > 0L &&
                System.currentTimeMillis() - lastFormActionAt < 8000L)
        val nowHb = System.currentTimeMillis()
        // Una lista (cuentas / destino / actividad) puede abrirse en otra ventana
        // sin los rótulos del formulario: seguir en el formulario, no navegar.
        val knownOptions = (FUNDS_OPTIONS + ACTIVITY_OPTIONS).map { plainText(it) }
        val optionListVisible = lower.map { plainText(it) }.count { l -> knownOptions.any { it == l } } >= 3
        val listPending = optionListVisible || ((pendingAccountKind != null || pendingFormChoiceKey != null) &&
            nowHb - lastFormActionAt < 10000L)
        setOverlayPassThrough(formVisible || listPending)
        if (formVisible || listPending) {
            if (lower.any { it.startsWith("realizando operaci") }) { hbWait(prefs, "BDV procesando"); return }
            // Huella pedida dentro de BDV: respetarla, sin tocar Continuar/Monto.
            if (listOf("huella", "biometr", "fingerprint").any { pj.contains(it) }) {
                hbWait(prefs, "BDV pide tu huella"); return
            }
            formStep(root, prefs)
            return
        }
        // Después del último Continuar, dar un margen corto a BDV antes de navegar.
        val finalAt = prefs.getLong("final_continue_at", 0L)
        if (finalAt > 0 && nowHb - finalAt < 4000L) {
            hbWait(prefs, "respuesta de BDV tras Continuar")
            return
        }
        val blocked = listOf(
            "coloca tu huella", "coloque su huella", "coloque el dedo", "toca el sensor",
            "autenticación biométrica", "autenticacion biometrica",
            "número de comprobante", "numero de comprobante",
            "límite de tu compra diaria", "limite de tu compra diaria"
        ).any { joined.contains(it) }
        if (blocked) { hbWait(prefs, "BDV pide huella / comprobante"); return }
        if (lower.any { it.startsWith("realizando operaci") }) {
            hbWait(prefs, "BDV procesando")
            return
        }

        val display = Point()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(display)
        if (display.y <= 0) return
        val now = System.currentTimeMillis()

        // Aviso del banco con un único botón Aceptar/OK (p. ej. "Las operaciones
        // cambiarias estarán disponibles más tarde. Intenta luego."): cerrarlo y
        // reintentar enseguida, sin esperas largas.
        val noticeWords = listOf(
            "más tarde", "mas tarde", "intenta luego", "intente luego", "cerrad",
            "no disponible", "error", "horario", "disponibles"
        )
        val ack = items.filter {
            val t = it.text.trim().lowercase(Locale.ROOT)
            (t == "aceptar" || t == "ok" || t == "entendido" || t == "cerrar") && !it.rect.isEmpty
        }.distinctBy { it.rect.flattenToString() }
        if (ack.size == 1 && noticeWords.any { joined.contains(it) }) {
            if (now - lastNoticeTapAt >= 500L) {
                lastNoticeTapAt = now
                compraAttempts = 0
                val a = ack.first()
                val how = smartClick(a.node, a.rect, 2)
                logStatus(prefs, "Ciclo $heartbeatCycles: BDV dice que Compra no está disponible; cierro el aviso ($how) y reintento.")
            }
            return
        }

        val submenuOpen = lower.contains("venta") && lower.contains("retiro")
        if (submenuOpen) {
            val compra = items.filter {
                isCompraLabel(it.text) && !it.rect.isEmpty &&
                    it.rect.centerY() >= (display.y * 0.40f).toInt() &&
                    it.rect.centerY() <= (display.y * 0.97f).toInt()
            }.distinctBy { it.rect.flattenToString() }
            if (compra.isNotEmpty()) {
                // Clic inmediato: ACTION_CLICK → contenedor padre clicable →
                // coordenadas del Rect visible. Se alterna el orden en cada
                // intento porque BDV a veces acepta el clic sin abrir nada.
                val c = compra.minByOrNull { it.rect.width() * it.rect.height() }!!
                val enabled = nodeEnabled(c.node)
                if (enabled) {
                    // Compra habilitada: clic inmediato (ACTION_CLICK → contenedor → Rect).
                    if (compraGreyLogged) {
                        compraGreyLogged = false
                        BotLog.add(prefs, "Compra se habilitó: entrando.")
                    }
                    if (now - lastCompraGestureAt >= 400L) {
                        lastCompraGestureAt = now
                        compraAttempts++
                        val how = smartClick(c.node, c.rect, 1)
                        if (how.isNotEmpty()) {
                            hbTapped()
                            rememberedCompra = android.graphics.PointF(c.rect.exactCenterX(), c.rect.exactCenterY())
                        }
                        // 29-dic AE: a los 10,0 s exactos revisar y abrir Divisas (sin esperar el latido).
                        val compraAt = now
                        mainHandler.postDelayed({
                            if (prefs.getBoolean("automation_active", false) && lastCompraGestureAt == compraAt) {
                                try { heartbeatStep(prefs) } catch (_: Exception) { }
                            }
                        }, 10_020L)
                        logStatus(prefs, "Ciclo $heartbeatCycles: Compra habilitada → ${how.ifEmpty { "Android rechazó el toque" }}.")
                    }
                } else {
                    // Compra en gris: no martillar. Se revisa el estado en cada
                    // latido (0,5 s) y solo se prueba un toque cada 2 s por si
                    // BDV no actualiza el estado accesible.
                    if (!compraGreyLogged) {
                        compraGreyLogged = true
                        BotLog.add(prefs, "Compra está en gris (BDV aún no la habilita). Reviso cada 0,5 s y entro apenas se active.")
                    }
                    hbTapped()
                    if (now - lastGreyTapAt >= 2000L && now - lastCompraGestureAt >= 400L) {
                        lastGreyTapAt = now
                        lastCompraGestureAt = now
                        compraAttempts++
                        smartClick(c.node, c.rect, compraAttempts)
                    }
                }
            } else {
                hbWait(prefs, "submenú abierto pero no veo Compra (probando OCR)")
                if (!tapRemembered(prefs, compra = true)) heartbeatOcr(expected, prefs)
            }
            return
        }

        // Inicio de BDV: tocar Divisas automáticamente (sin esperar tu dedo).
        // Acepta "Divisas" como texto o descripción ("Divisas, pestaña…") y
        // prefiere el de la barra inferior.
        val divisasAll = items.filter {
            plainText(it.text).startsWith("divisas") && !it.rect.isEmpty &&
                it.rect.centerY() >= (display.y * 0.30f).toInt()
        }.distinctBy { it.rect.flattenToString() }
        // 29-dic AD: tras tocar Compra, 10 s sin tocar Divisas (BDV tarda eso en volver a habilitar
        // Compra). Al abrir Divisas, Compra se toca a los 0,1 s (revisión rápida, sin esperar el latido).
        // 29-dic AB: solo el botón Divisas de la barra inferior (nunca un texto «Divisas»
        // en medio de la pantalla) y nunca justo después de tocar Compra o de un aviso:
        // BDV tarda en abrir el formulario y un toque ahí lo sacaba a otra pantalla.
        val divisas = divisasAll.filter { it.rect.centerY() >= (display.y * 0.80f).toInt() }
        if (divisas.isNotEmpty() && (now - lastCompraGestureAt < 10000L || now - lastAvisoAt < 250L)) {
            hbWait(prefs, "Compra tocada: espero 10 s a que BDV la vuelva a habilitar antes de abrir Divisas")
            return
        }
        if (divisas.isNotEmpty()) {
            compraGreyLogged = false
            if (now - lastDivisasGestureAt >= 500L) {
                lastDivisasGestureAt = now
                compraAttempts = 0
                val d = divisas.maxByOrNull { it.rect.centerY() }!!
                val r = d.rect
                heartbeatCycles++
                // Clic real de accesibilidad primero; coordenadas solo dentro del propio botón.
                val how = smartClick(d.node, r, 1)
                if (how.isNotEmpty()) {
                    hbTapped()
                    rememberedDivisas = android.graphics.PointF(r.exactCenterX(), r.exactCenterY())
                }
                logStatus(prefs, "Autoclic ciclo $heartbeatCycles: abriendo Divisas desde Inicio (${how.ifEmpty { "Android rechazó el toque" }}).")
                // 29-dic AD: revisar a los 0,1 / 0,2 / 0,3 s para tocar Compra apenas se despliegue el submenú.
                for (d in longArrayOf(100L, 200L, 300L)) {
                    mainHandler.postDelayed({
                        if (prefs.getBoolean("automation_active", false)) {
                            try { heartbeatStep(prefs) } catch (_: Exception) { }
                        }
                    }, d)
                }
            }
            return
        }
        // 29-dic AB: sin Divisas en la barra inferior. Nada de tocar la posición
        // recordada (eso abría Tarjetas / Abrir cuenta). Si BDV quedó en otra pantalla
        // (sin barra inferior) unos 2 s, se vuelve con Atrás (máx. 2 veces).
        if (now - lastCompraGestureAt < 10000L || now - lastAvisoAt < 250L) {
            hbWait(prefs, "BDV está cambiando de pantalla"); return
        }
        if (lastScreenName == "Sin reconocer" && !prefs.getBoolean("final_continue_sent", false)) {
            if (unknownSince == 0L) unknownSince = now
            if (now - unknownSince >= 2000L && navBackPresses < 2 && now - lastDivisasGestureAt >= 1500L) {
                navBackPresses++
                lastDivisasGestureAt = now
                unknownSince = now
                performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                BotLog.add(prefs, "BDV quedó en otra pantalla (no es Inicio ni Divisas): toco Atrás para volver (vez $navBackPresses de 2).")
                return
            }
            if (navBackPresses >= 2) {
                hbWait(prefs, "BDV sigue fuera de Inicio; vuelve a Inicio a mano y sigo con Divisas → Compra")
                return
            }
        }
        hbWait(prefs, "no encuentro Divisas ni Compra en pantalla (probando OCR)")
        heartbeatOcr(expected, prefs)
    }

    /**
     * Guardián anti-congelamiento: si pasan 4 s sin ningún toque del ciclo,
     * toca la última posición donde Divisas (o Compra) funcionó.
     */
    private fun tapRemembered(prefs: android.content.SharedPreferences, compra: Boolean): Boolean {
        val p = (if (compra) rememberedCompra else rememberedDivisas) ?: return false
        // Nunca tocar la posición recordada dentro de los formularios de compra.
        if (lastScreenName.startsWith("Pantalla") || lastScreenName.startsWith("Comprobante") ||
            prefs.getBoolean("final_continue_sent", false) ||
            System.currentTimeMillis() - lastFormActionAt < 6000L) return false
        val now = System.currentTimeMillis()
        if (now - hbLastTapAt < 4000L || now - lastDivisasGestureAt < 1500L || now - lastCompraGestureAt < 700L) return false
        if (!sendTap(p.x, p.y)) return false
        hbTapped()
        if (compra) {
            lastCompraGestureAt = now
            BotLog.add(prefs, "Autoclic ciclo $heartbeatCycles: tocando Compra (posición recordada).")
        } else {
            lastDivisasGestureAt = now
            heartbeatCycles++
            BotLog.add(prefs, "Autoclic ciclo $heartbeatCycles: abriendo Divisas (posición recordada).")
        }
        return true
    }

    /** Respaldo OCR del latido: toca Compra (submenú abierto) o Divisas (barra inferior). */
    private fun heartbeatOcr(expected: String, prefs: android.content.SharedPreferences) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val now = System.currentTimeMillis()
        // Si una lectura OCR quedó colgada, liberarla para no congelar el ciclo.
        if (ocrInFlight && now - ocrInFlightSince > 6000L) ocrInFlight = false
        if (ocrInFlight || now - lastHeartbeatOcrAt < 1500L || now - lastScreenshotRequestAt < 900L) return
        lastHeartbeatOcrAt = now
        lastScreenshotRequestAt = now
        ocrInFlight = true
        ocrInFlightSince = now
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val bitmap: Bitmap?
                    try {
                        val hb = screenshot.hardwareBuffer
                        val hw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                        bitmap = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        hb.close()
                    } catch (_: Exception) {
                        ocrInFlight = false
                        return
                    }
                    if (bitmap == null) { ocrInFlight = false; return }
                    textRecognizer.process(InputImage.fromBitmap(bitmap, 0))
                        .addOnSuccessListener(mainExecutor) { result ->
                            try {
                                val activePkg = rootInActiveWindow?.packageName?.toString()
                                if (prefs.getBoolean("automation_active", false) &&
                                    (activePkg == null || activePkg == expected)) {
                                    val own = ownOverlayRects(bitmap.width)
                                    val lines = result.textBlocks.flatMap { it.lines }.filter { l ->
                                        val b = l.boundingBox
                                        b == null || own.none { android.graphics.Rect.intersects(it, b) }
                                    }
                                    fun norm(v: String) = v.trim().lowercase(Locale.ROOT)
                                        .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
                                    val labels = lines.map { norm(it.text) }
                                    val form = labels.any {
                                        it == "monto" || it.startsWith("monto maximo") || it.startsWith("monto máximo") ||
                                            it.startsWith("cuenta a debitar") || it.startsWith("cuenta destino")
                                    }
                                    val h = bitmap.height
                                    val submenu = labels.contains("venta") && labels.contains("retiro")
                                    // Buscar también palabra por palabra: a veces el OCR junta
                                    // toda la barra inferior ("Inicio Pagos Divisas Más") en una línea.
                                    val words = lines.flatMap { l -> l.elements.map { norm(it.text) to it.boundingBox } }
                                    val box: android.graphics.Rect? = when {
                                        form -> null
                                        submenu -> (lines.filter { norm(it.text) == "compra" }.mapNotNull { it.boundingBox }
                                            .ifEmpty { words.filter { it.first == "compra" }.mapNotNull { it.second } })
                                            .filter { it.centerY() >= (h * 0.40f).toInt() }
                                            .maxByOrNull { it.centerY() }
                                        else -> (lines.filter { norm(it.text) == "divisas" }.mapNotNull { it.boundingBox }
                                            .ifEmpty { words.filter { it.first == "divisas" || it.first == "divisa" }.mapNotNull { it.second } })
                                            .filter { it.centerY() >= (h * 0.85f).toInt() }
                                            .maxByOrNull { it.centerY() }
                                    }
                                    if (box == null && !form && hbOcrMissLoggedCycle != heartbeatCycles) {
                                        hbOcrMissLoggedCycle = heartbeatCycles
                                        val bottom = lines.filter { (it.boundingBox?.centerY() ?: 0) >= (h * 0.80f).toInt() }
                                            .joinToString(" | ") { it.text }.take(120)
                                        BotLog.add(prefs, "OCR no halló ${if (submenu) "Compra" else "Divisas"}. Abajo leí: ${bottom.ifBlank { "nada" }}")
                                    }
                                    if (box != null) {
                                        val display = Point()
                                        @Suppress("DEPRECATION")
                                        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(display)
                                        val x = box.exactCenterX() * display.x / bitmap.width
                                        val y = box.exactCenterY() * display.y / bitmap.height
                                        val t = System.currentTimeMillis()
                                        if (sendTap(x, y)) {
                                            hbTapped()
                                            if (submenu) rememberedCompra = android.graphics.PointF(x, y)
                                            else rememberedDivisas = android.graphics.PointF(x, y)
                                            if (submenu) {
                                                lastCompraGestureAt = t
                                                prefs.edit().putString("last_service_status", "Autoclic ciclo $heartbeatCycles: tocando Compra (OCR).").apply()
                                            } else {
                                                lastDivisasGestureAt = t
                                                heartbeatCycles++
                                                prefs.edit().putString("last_service_status", "Autoclic ciclo $heartbeatCycles: abriendo Divisas (OCR).").apply()
                                            }
                                        }
                                    }
                                }
                            } catch (_: Exception) {
                            } finally {
                                bitmap.recycle()
                                ocrInFlight = false
                            }
                        }
                        .addOnFailureListener(mainExecutor) {
                            bitmap.recycle()
                            ocrInFlight = false
                        }
                }

                override fun onFailure(errorCode: Int) {
                    ocrInFlight = false
                }
            })
        } catch (_: Exception) {
            ocrInFlight = false
        }
    }

    private fun startContinueRetry(expectedPackage: String) {
        if (continueRetryLoopActive) return
        continueRetryLoopActive = true
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)

        fun inspectAndRetry() {
            if (!prefs.getBoolean("automation_active", false)) {
                continueRetryLoopActive = false
                return
            }
            val root = rootInActiveWindow
            if (root == null ||
                !isExpectedBdvWindow(root.packageName?.toString(), expectedPackage)) {
                continueRetryLoopActive = false
                return
            }

            val visibleLabels = mutableListOf<String>()
            fun collectFormLabels(node: AccessibilityNodeInfo?) {
                if (node == null || visibleLabels.size >= 160) return
                if (!node.isEditable) {
                    node.text?.toString()?.takeIf { it.isNotBlank() }?.let(visibleLabels::add)
                    node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(visibleLabels::add)
                }
                for (i in 0 until node.childCount) collectFormLabels(node.getChild(i))
            }
            collectFormLabels(root)

            // Require the editable, uniquely labelled amount field as well:
            // never reuse this retry loop on a later review/approval screen.
            val amountField = findUniquelyLabelledAmountField(root)
            val purchaseFormVisible = amountField != null && visibleLabels.any {
                val label = it.trim().trimEnd(':')
                label.equals("Monto", true) ||
                    label.equals("Cuenta a debitar", true) ||
                    label.equals("Cuenta destino", true) ||
                    label.equals("Cuenta de destino", true)
            }
            if (!purchaseFormVisible) {
                continueRetryLoopActive = false
                return
            }

            val continueVisible = visibleLabels.any {
                it.trim().trimEnd(':').equals("Continuar", true)
            }
            if (continueVisible && clickUniqueExactLabel(root, "Continuar")) {
                continueRetryLoopActive = false
                prefs.edit().putString(
                    "last_service_status",
                    "El botón Continuar se habilitó; toque automático ejecutado en el formulario de Compra."
                ).apply()
                return
            }

            mainHandler.postDelayed({ inspectAndRetry() }, 350L)
        }

        mainHandler.post { inspectAndRetry() }
    }

    private fun isCompraLabel(value: String): Boolean {
        val label = value.trim().trimEnd(':').replace(Regex("""\s+"""), " ")
        return label.equals("Compra", true) || label.equals("Compra de divisas", true)
    }

    private fun chooseProbeAmount(
        prefs: android.content.SharedPreferences,
        configuredTarget: Double?,
        afterMechanismClosed: Boolean
    ): Double? {
        // En cualquier apertura, primera o segunda, el usuario decide el monto
        // en la pantalla principal. El servicio nunca lo sustituye ni lo calcula.
        val currentBdvLimit = prefs.getString("limit_usd", null)
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
        val balanceLabel = prefs.getString("visible_balance_ves", null).orEmpty()
        val rate = prefs.getString("bcv_rate", null)?.toDoubleOrNull()
        val balance = Regex("""([0-9][0-9.,]*)""").find(balanceLabel)?.groupValues?.get(1)
            ?.let { raw ->
                val normalized = when {
                    raw.contains(',') && raw.contains('.') -> if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) raw.replace(".", "").replace(',', '.') else raw.replace(",", "")
                    raw.contains(',') -> raw.replace(',', '.')
                    else -> raw
                }
                normalized.toDoubleOrNull()
            }
        if (balance == null || rate == null || rate <= 0) {
            prefs.edit().putString("last_service_status",
                "No puedo verificar el saldo en bolívares y la tasa vigente; no rellenaré un monto hasta tener esos datos.").apply()
            return null
        }
        val requested = configuredTarget?.takeIf { it.isFinite() && it > 0 } ?: run {
            prefs.edit().putString("last_service_status",
                "Indica el monto exacto en USD en la pantalla principal antes de pulsar START.").apply()
            return null
        }
        if (requested > 500.0) {
            prefs.edit().putString("last_service_status",
                "El máximo permitido es 500 USD. No se enviará un monto superior.").apply()
            return null
        }
        val commissionEnabled = prefs.getBoolean("commission_enabled", false)
        val requiredVes = requested * rate * if (commissionEnabled) 1.005 else 1.0
        if (balance + 0.000001 < requiredVes) {
            val requiredUsdWithFee = requiredVes / rate
            prefs.edit().putString("last_service_status",
                "El saldo leído no alcanza para ${requested} USD${if (commissionEnabled) " más la comisión del 0,5 %" else ""}. Se requieren Bs. ${String.format(Locale.US, "%.2f", requiredVes)} y hay Bs. ${String.format(Locale.US, "%.2f", balance)}. No se enviará la compra.").apply()
            return null
        }
        if (currentBdvLimit != null && requested > currentBdvLimit + 0.000001) {
            prefs.edit().putString("last_service_status",
                "El monto requerido (${requested} USD) supera el máximo vigente de BDV (${currentBdvLimit} USD). No se enviará la compra.").apply()
            return null
        }
        return requested
    }

    /** Rectángulos en pantalla de las ventanas propias del bot (registro y START). */
    private fun ownOverlayRects(bitmapWidth: Int): List<android.graphics.Rect> {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val scale = if (bitmapWidth > 0) bitmapWidth.toFloat() / screenW else 1f
        val margin = 12
        return listOfNotNull(logOverlay, floatingStartButton).mapNotNull { v ->
            if (!v.isAttachedToWindow || v.width <= 0 || v.height <= 0) return@mapNotNull null
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            android.graphics.Rect(
                (loc[0] * scale).toInt() - margin,
                (loc[1] * scale).toInt() - margin,
                ((loc[0] + v.width) * scale).toInt() + margin,
                ((loc[1] + v.height) * scale).toInt() + margin
            )
        }
    }

    /**
     * Ante un rechazo explícito de saldo, detiene el bot y solicita un nuevo monto.
     * Nunca reenvía el mismo monto ni intenta atravesar una pantalla de revisión.
     */
    private fun handleInsufficientBalance(
        prefs: android.content.SharedPreferences,
        root: AccessibilityNodeInfo?,
        message: String
    ): Boolean {
        val lower = message.lowercase()
        val insufficient = listOf(
            "saldo insuficiente",
            "fondos insuficientes",
            "no posee saldo suficiente",
            "no tienes saldo suficiente",
            "saldo disponible insuficiente",
            "monto supera el saldo disponible"
        ).any { lower.contains(it) }
        if (!insufficient) {
            if (prefs.getBoolean("balance_rejection_handled", false)) {
                prefs.edit().putBoolean("balance_rejection_handled", false).apply()
            }
            return false
        }
        if (prefs.getBoolean("balance_rejection_handled", false)) return true

        // Never silently replace the amount selected by the person with a
        // hard-coded lower tier. Stop and ask them to choose a new amount
        // on the main screen; the next START will validate fresh BDV data.
        prefs.edit()
            .putBoolean("balance_rejection_handled", true)
            .putBoolean("automation_active", false)
            .putBoolean("probe_submitted", false)
            .putBoolean("limit_retry_pending", false)
            .putBoolean("limit_back_sent", false)
            .putBoolean("final_amount_submitted", false)
            .remove("balance_retry_ceiling_usd")
            .putString(
                "last_service_status",
                "BDV rechazó el monto: el saldo no alcanza. Bot detenido. Ajusta el monto en la pantalla principal y vuelve a pulsar START."
            )
            .apply()
        if (root != null) clickUniqueExactLabel(root, "Aceptar")
        updateFloatingButton()
        Toast.makeText(
            this,
            "El saldo no alcanza. Ajusta el monto en BDV-Autoclicker y pulsa START nuevamente.",
            Toast.LENGTH_LONG
        ).show()
        return true
    }

    private fun isExpectedBdvWindow(activePackage: String?, expectedPackage: String): Boolean {
        // The configured package is discovered from an installed app entry.
        // Substring matching is unsafe: unrelated apps can contain "bdv" or
        // "venezuela" in their package name. Fail closed if unset or different.
        if (activePackage.isNullOrBlank() || expectedPackage.isBlank()) return false
        return activePackage.equals(expectedPackage, ignoreCase = false)
    }

    // If Android refuses the screenshot/OCR path, fall back to an exact,
    // unique Accessibility click. Never choose Compra until Divisas was
    // positively selected, and never act on a purchase form.
    private fun fallbackAccessibilityNavigation(expectedPackage: String, allowed: Boolean) {
        if (!allowed) return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (!prefs.getBoolean("automation_active", false)) return
        val root = rootInActiveWindow ?: return
        if (!isExpectedBdvWindow(rootInActiveWindow?.packageName?.toString(), expectedPackage)) return
        val labels = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo?) {
            if (node == null || labels.size >= 160) return
            if (!node.isEditable) {
                node.text?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
                node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
            }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        collect(root)
        val formVisible = labels.any {
            val value = it.trim().trimEnd(':')
            value.equals("Monto", true) || value.equals("Cuenta a debitar", true) ||
                value.equals("Cuenta destino", true) || value.startsWith("Monto máximo", true)
        }
        if (formVisible) return
        val hasDivisas = labels.any { it.trim().equals("Divisas", true) }
        // Compra is NEVER clicked through this generic fallback. Its only
        // permitted paths are the dedicated bottom-navigation watcher and
        // OCR after validating the label's position in the bottom strip.
        val target = if (hasDivisas && !lastClickedTarget.equals("Divisas", true)) {
            "Divisas"
        } else {
            null
        } ?: return
        tapUniqueVisibleDivisas(root)
    }

    private fun requestOcrNavigation(expectedPackage: String, allowNavigationTapsRequested: Boolean = true) {
        // El OCR queda solo para leer saldos/límites; la navegación la hace el latido.
        val allowNavigationTaps = LEGACY_NAVIGATION && allowNavigationTapsRequested
        val now = System.currentTimeMillis()
        // Mientras el latido navega Divisas -> Compra, esta lectura (solo saldos)
        // no debe acaparar las capturas de pantalla que el latido necesita.
        val navigating = lastScreenName.startsWith("Submenú") || lastScreenName.startsWith("Inicio") ||
            lastScreenName == "Sin reconocer" || lastScreenName.startsWith("Aviso")
        if (!LEGACY_NAVIGATION && navigating &&
            getSharedPreferences("bdv_state", MODE_PRIVATE).getBoolean("automation_active", false)) {
            if (now - lastEventOcrAt < 8000L) return
        }
        if (ocrInFlight && now - ocrInFlightSince > 6000L) ocrInFlight = false
        if (ocrInFlight || now - lastOcrTapAt < 500 || now - lastScreenshotRequestAt < 900) return
        lastEventOcrAt = now
        lastScreenshotRequestAt = now
        ocrInFlight = true
        ocrInFlightSince = now
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val hardwareBuffer = screenshot.hardwareBuffer
                        val hardwareBitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, screenshot.colorSpace)
                        val bitmap = hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                        hardwareBitmap?.recycle()
                        hardwareBuffer.close()
                        if (bitmap == null) {
                            ocrInFlight = false
                            fallbackAccessibilityNavigation(expectedPackage, allowNavigationTaps)
                            return
                        }
                        textRecognizer.process(InputImage.fromBitmap(bitmap, 0))
                            .addOnSuccessListener(mainExecutor) { result ->
                                try {
                                    // Match individual lines: one text block can contain multiple menu labels.
                                    val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                                    val activePackage = rootInActiveWindow?.packageName?.toString()
                                    // OCR is asynchronous. Never dispatch a delayed tap if the
                                    // user paused the bot or left the configured BDV app meanwhile.
                                    if (!isExpectedBdvWindow(activePackage, expectedPackage)) {
                                        return@addOnSuccessListener
                                    }
                                    // Ignorar el texto del propio bot (registro flotante y START):
                                    // la captura incluye esas ventanas y sus mensajes no son de BDV.
                                    val ownRects = ownOverlayRects(bitmap.width)
                                    val lines = result.textBlocks.flatMap { it.lines }.filter { line ->
                                        val b = line.boundingBox
                                        b == null || ownRects.none { android.graphics.Rect.intersects(it, b) }
                                    }
                                    val ocrMessage = lines.joinToString("\n") { it.text }.lowercase()

                                    // OCR de solo lectura para saldos que BDV dibuja como imagen/canvas.
                                    // Solo se guardan cifras cuando la pantalla identifica expresamente
                                    // la cuenta correspondiente y no parece ser el formulario de compra.
                                    val ocrPurchaseForm = listOf(
                                        "cuenta a debitar", "cuenta destino", "destino de los fondos",
                                        "monto máximo", "monto maximo"
                                    ).any { ocrMessage.contains(it) }
                                    if (!ocrPurchaseForm) {
                                        fun balanceAfterHeading(pattern: Regex, currency: Regex): String? {
                                            val match = pattern.find(ocrMessage) ?: return null
                                            val nearby = ocrMessage.substring(match.range.last + 1)
                                                .take(140)
                                            val amountMatch = currency.find(nearby)
                                                ?: Regex("""[0-9][0-9.,]*""").find(nearby)
                                            return amountMatch?.value?.takeIf { it.any(Char::isDigit) }
                                        }
                                        val vesOcr = balanceAfterHeading(
                                            Regex("""saldo\s+cuenta\s+corriente|cuenta\s+corriente"""),
                                            Regex("""(?:bs\.?\s*)?[0-9][0-9.,]*""")
                                        )
                                        val usdOcr = balanceAfterHeading(
                                            Regex("""saldo\s+cuenta\s+usd|cuenta\s+usd"""),
                                            Regex("""(?:\$|usd\s*)[0-9][0-9.,]*""")
                                        )
                                        if (vesOcr != null || usdOcr != null) {
                                            val edit = prefs.edit()
                                            if (vesOcr != null) edit.putString("visible_balance_ves", vesOcr)
                                            if (usdOcr != null) edit.putString("visible_balance_usd", usdOcr)
                                            edit.putLong("visible_balance_updated_at", System.currentTimeMillis())
                                                .putBoolean("bdv_logged_in", true)
                                                .putString("last_service_status", "Saldos BDV leídos mediante OCR de solo lectura.")
                                                .apply()
                                        }
                                    }

                                    // Los clics OCR solo se consideran si START sigue activo.
                                    if (!prefs.getBoolean("automation_active", false)) {
                                        return@addOnSuccessListener
                                    }
                                    if (handleInsufficientBalance(
                                            prefs, rootInActiveWindow, ocrMessage
                                        )) return@addOnSuccessListener

                                    if (ocrMessage.contains("excediste el límite de tu compra diaria") ||
                                        ocrMessage.contains("excediste el limite de tu compra diaria")) {
                                        prefs.edit().putBoolean("automation_active", false)
                                            .putString("last_service_status", "BDV indicó que excediste el límite diario. Bot detenido; no se intentará otra compra.").apply()
                                        updateFloatingButton()
                                        Toast.makeText(this@BdvAccessibilityService,
                                            "BDV indicó que excediste el límite diario. Bot detenido.",
                                            Toast.LENGTH_LONG).show()
                                        return@addOnSuccessListener
                                    }
                                    if (ocrMessage.contains("mecanismo cerrado")) {
                                        if (!restartPending) {
                                            restartPending = true
                                            lastActionKey = ""
                                            lastActionScreenSignature = ""
                                            lastFilledFieldKey = ""
                                            lastClickedTarget = ""
                                            flowResetForNewLimit(prefs)
                                            Toast.makeText(this@BdvAccessibilityService,
                                                "Mecanismo cerrado. Descartando el límite anterior; esperando el nuevo máximo de BDV.",
                                                Toast.LENGTH_LONG).show()
                                        }
                                        // No navegar desde un mensaje OCR: esperar a que
                                        // BDV exponga el menú y su control de cierre.
                                        return@addOnSuccessListener
                                    }
                                    if ((ocrPurchaseForm || prefs.getBoolean("probe_submitted", false)) &&
                                        (ocrMessage.contains("error inesperado") ||
                                        ocrMessage.contains("error interno") ||
                                        ocrMessage.contains("ocurrio un error") ||
                                        ocrMessage.contains("ocurrió un error"))) {
                                        // Error de BDV leído por OCR: no detener el bot.
                                        prefs.edit().putString(
                                            "last_service_status",
                                            "BDV mostró un error; el bot sigue intentando Continuar."
                                        ).apply()
                                        return@addOnSuccessListener
                                    }
                                    // On some BDV versions the large form is a canvas and
                                    // its maximum is invisible to AccessibilityNodeInfo.
                                    // Read the exact "Monto máximo" notice locally with OCR.
                                    val maxMatch = Regex("""monto\s+m[aá]ximo[^0-9]{0,100}([0-9][0-9.,]*)""")
                                        .find(result.text.lowercase())
                                    if (maxMatch != null) {
                                        val raw = maxMatch.groupValues[1]
                                        val normalized = when {
                                            raw.contains(',') && raw.contains('.') -> if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) raw.replace(".", "").replace(',', '.') else raw.replace(",", "")
                                            raw.contains(',') -> raw.replace(',', '.')
                                            else -> raw
                                        }
                                        val maximum = normalized.toDoubleOrNull()
                                        if (maximum != null && maximum > 0 && maximum.isFinite()) {
                                            val state = getSharedPreferences("bdv_state", MODE_PRIVATE)
                                            state.edit().putString("limit_text", raw)
                                                .putString("limit_usd", maximum.toString()).apply()
                                            val requested = state.getString("target_usd", null)?.let { parseBdvNumber(it) }
                                            val status = if (requested != null && requested > maximum + 0.000001) {
                                                "BDV muestra un máximo de $raw USD y configuraste $requested USD. No se cambia el monto ni se regresa; revisa el límite."
                                            } else {
                                                "Máximo vigente de BDV detectado por OCR: $raw USD. Se conserva el monto configurado."
                                            }
                                            state.edit().putString("last_service_status", status).apply()
                                        }
                                    }
                                    val ocrShowsPurchaseForm = lines.any {
                                        it.text.trim().trimEnd(':').equals("Monto", true) ||
                                            it.text.trim().startsWith("Monto máximo", true) ||
                                            it.text.trim().startsWith("Cuenta a debitar", true) ||
                                            it.text.trim().startsWith("Cuenta destino", true)
                                    }
                                    if (allowNavigationTaps && !ocrShowsPurchaseForm) {
                                        fun normalizedNavigationLabel(value: String): String =
                                            value.trim().lowercase()
                                                .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
                                                .replace(Regex("""\s+"""), " ").trim()
                                        // Match complete labels despite OCR punctuation/spacing changes.
                                        val divisas = lines.filter { line ->
                                            val label = normalizedNavigationLabel(line.text)
                                            val box = line.boundingBox
                                            (label == "divisas" || label == "menu divisas") &&
                                                box != null &&
                                                box.centerY() >= (bitmap.height * 0.68f).toInt() &&
                                                box.centerY() <= (bitmap.height * 0.94f).toInt()
                                        }
                                        // BDV menu placement varies; allow the lower 28% of the screen.
                                        // The form guard above prevents taps on purchase-form controls.
                                        val compra = lines.filter {
                                            val label = normalizedNavigationLabel(it.text)
                                            label == "compra" || label == "compra de divisas"
                                        }.filter { line ->
                                            val box = line.boundingBox
                                            box != null && box.centerY() >= (bitmap.height * 0.48f).toInt() &&
                                box.centerY() <= (bitmap.height * 0.88f).toInt()
                                        }
                                        val divisasY = divisas.firstOrNull()?.boundingBox?.centerY()
                                        val compraY = compra.firstOrNull()?.boundingBox?.centerY()
                                        val diagnostic = "OCR: ${lines.size} líneas; Divisas=${divisas.size}" +
                                            (divisasY?.let { " (y ${it * 100 / bitmap.height}%)" } ?: "") +
                                            "; Compra=${compra.size}" +
                                            (compraY?.let { " (y ${it * 100 / bitmap.height}%)" } ?: "") +
                                            "; formulario=no."
                                        prefs.edit().putString("last_service_status", diagnostic).apply()
                                        if (divisas.size == 1 && !lastClickedTarget.equals("Divisas", ignoreCase = true)) {
                                            dispatchOcrTap(divisas.first().boundingBox, "Divisas", bitmap.width, bitmap.height, expectedPackage)
                                        } else if (lastClickedTarget.equals("Divisas", ignoreCase = true) && compra.size == 1) {
                                            dispatchOcrTap(compra.first().boundingBox, "Compra", bitmap.width, bitmap.height, expectedPackage)
                                        } else if (lastClickedTarget.equals("Divisas", ignoreCase = true) && compra.isEmpty()) {
                                            // El submenú puede estar desplegándose o BDV puede tardar
                                            // en habilitar Compra. Nunca volver a tocar Divisas aquí:
                                            // ese toque lo cerraría y reiniciaría el ciclo.
                                            startCompraEnableWatch(expectedPackage)
                                            mainHandler.postDelayed({
                                                val currentPackage = rootInActiveWindow?.packageName?.toString()
                                                if (prefs.getBoolean("automation_active", false) &&
                                                    lastClickedTarget.equals("Divisas", ignoreCase = true) &&
                                                    isExpectedBdvWindow(currentPackage, expectedPackage)) {
                                                    requestOcrNavigation(expectedPackage, allowNavigationTaps)
                                                }
                                            }, 650L)
                                        } else if (divisas.isEmpty() && compra.isEmpty()) {
                                            mainHandler.postDelayed({
                                                val currentPackage = rootInActiveWindow?.packageName?.toString()
                                                if (prefs.getBoolean("automation_active", false) && isExpectedBdvWindow(currentPackage, expectedPackage)) {
                                                    requestOcrNavigation(expectedPackage, allowNavigationTaps)
                                                }
                                            }, 900L)
                                        }
                                    } else if (allowNavigationTaps) {
                                        prefs.edit().putString("last_service_status",
                                            "OCR reconoció campos del formulario BDV; no se pulsa el menú para evitar tocar el formulario.").apply()
                                    }
                                } finally {
                                    bitmap.recycle()
                                    ocrInFlight = false
                                }
                            }
                            .addOnFailureListener(mainExecutor) {
                                bitmap.recycle()
                                ocrInFlight = false
                                getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                                    .putString("last_service_status", "OCR local no pudo leer la pantalla BDV: ${it.message ?: "error"}")
                                    .apply()
                                fallbackAccessibilityNavigation(expectedPackage, allowNavigationTaps)
                            }
                    } catch (e: Exception) {
                        ocrInFlight = false
                        getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                            .putString("last_service_status", "No se pudo procesar la captura OCR: ${e.message ?: "error"}")
                            .apply()
                        fallbackAccessibilityNavigation(expectedPackage, allowNavigationTaps)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    ocrInFlight = false
                    val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        prefs.edit().putString(
                            "last_service_status",
                            "Android limitó la frecuencia de captura (código 3). Reintentando en 2,8 segundos; no se abandona la navegación."
                        ).apply()
                        mainHandler.postDelayed({
                            val activePackage = rootInActiveWindow?.packageName?.toString()
                            if (prefs.getBoolean("automation_active", false) &&
                                isExpectedBdvWindow(activePackage, expectedPackage)) {
                                requestOcrNavigation(expectedPackage, allowNavigationTaps)
                            }
                        }, 2800L)
                    } else {
                        val reason = when (errorCode) {
                            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "error interno de Android"
                            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "servicio sin permiso de captura"
                            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "pantalla no válida"
                            else -> "error $errorCode"
                        }
                        prefs.edit().putString(
                            "last_service_status",
                            "Captura OCR no disponible ($reason); buscando controles accesibles exactos."
                        ).apply()
                        fallbackAccessibilityNavigation(expectedPackage, allowNavigationTaps)
                    }
                }
            })
        } catch (e: Exception) {
            ocrInFlight = false
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putString("last_service_status", "OCR no disponible: ${e.message ?: "error"}")
                .apply()
        }
    }

    private fun dispatchOcrTap(
        bounds: android.graphics.Rect?,
        target: String,
        bitmapWidth: Int,
        bitmapHeight: Int,
        expectedPackage: String
    ) {
        // OCR coordinates are diagnostic only. Never convert them into taps:
        // on some Android/BDV layouts the screenshot origin and gesture origin
        // differ, which can hit an adjacent bottom-navigation item (e.g. Tarjeta).
        if (target != "Divisas" && target != "Compra") return
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        // Divisas dibujado fuera del árbol accesible: tocar el texto que el OCR
        // vio, solo si está en la barra inferior (12 % final de la pantalla).
        if (target == "Divisas" && bounds != null && bitmapWidth > 0 && bitmapHeight > 0 &&
            bounds.centerY() >= (bitmapHeight * 0.88f).toInt() &&
            !lastClickedTarget.equals("Divisas", true)) {
            val display = Point()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(display)
            val now = System.currentTimeMillis()
            if (display.x > 0 && display.y > 0 && now - lastDivisasGestureAt >= 1500L) {
                lastDivisasGestureAt = now
                val x = bounds.exactCenterX() * display.x / bitmapWidth
                val y = bounds.exactCenterY() * display.y / bitmapHeight
                val path = Path().apply { moveTo(x, y) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
                    .build()
                if (dispatchGesture(gesture, null, null)) {
                    lastClickedTarget = "Divisas"
                    lastNavigationClickAt = now
                    prefs.edit().putString("last_service_status", "Toque real enviado sobre Divisas (por lectura de pantalla).").apply()
                    startCompraEnableWatch(expectedPackage)
                    mainHandler.postDelayed({
                        val r = rootInActiveWindow
                        val txt = mutableListOf<String>()
                        fun c(n: AccessibilityNodeInfo?) {
                            if (n == null || txt.size > 200) return
                            n.text?.toString()?.trim()?.lowercase()?.let { if (it.isNotBlank()) txt.add(it) }
                            for (i in 0 until n.childCount) c(n.getChild(i))
                        }
                        c(r)
                        if (lastClickedTarget.equals("Divisas", true) &&
                            !(txt.contains("venta") && txt.contains("retiro"))) {
                            lastClickedTarget = ""
                            compraEnableWatchActive = false
                        }
                    }, 2500L)
                    return
                }
            }
        }
        // El OCR reconoce el texto, pero nunca toca por coordenadas. Mantener START
        // activo y esperar/reintentar el clic semántico cuando Android exponga el control.
        prefs.edit()
            .putBoolean("automation_active", true)
            .putString(
                "last_service_status",
                "START activo. OCR reconoció $target; esperando el control accesible exacto. No se enviaron coordenadas ni clics aproximados."
            )
            .apply()
        updateFloatingButton()
        mainHandler.postDelayed({
            val currentRoot = rootInActiveWindow
            val currentPackage = currentRoot?.packageName?.toString()
            if (prefs.getBoolean("automation_active", false) &&
                isExpectedBdvWindow(currentPackage, expectedPackage)) {
                fallbackAccessibilityNavigation(expectedPackage, LEGACY_NAVIGATION)
            }
        }, 700L)
    }

    /**
     * Returns visible account option labels matching the requested currency.
     * We intentionally require a clear account-type phrase and exactly one
     * distinct label before any click is attempted.
     */
    private fun collectAccountOptionLabels(root: AccessibilityNodeInfo, kind: String): List<String> {
        val found = linkedSetOf<String>()
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (!node.isEditable) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val candidates = listOf(text, desc).filter { it.isNotBlank() }
                for (label in candidates) {
                    val lower = label.lowercase()
                    val isAccount = lower.contains("cuenta") || lower.contains("saldo cuenta")
                    val matchesCurrency = if (kind == "VES") {
                        lower.contains("cuenta corriente") ||
                            lower.contains("bolívar") || lower.contains("bolivar") ||
                            lower.contains("bs.")
                    } else {
                        lower.contains("cuenta usd") || lower.contains("dólar") ||
                            lower.contains("dolar") || Regex("""\busd\b""").containsMatchIn(lower)
                    }
                    val excludesOtherCurrency = if (kind == "VES") {
                        !lower.contains("usd") && !lower.contains("dólar") && !lower.contains("dolar")
                    } else {
                        !lower.contains("bolívar") && !lower.contains("bolivar") && !lower.contains("bs.")
                    }
                    if (isAccount && matchesCurrency && excludesOtherCurrency) found.add(label)
                }
            }
            for (i in 0 until node.childCount) walk(node.getChild(i))
        }
        walk(root)
        return found.toList()
    }

    /**
     * Clicks a single exact navigation label, if it resolves to one unique
     * clickable node (or clickable ancestor). Ambiguous matches are ignored.
     */
    /**
     * BDV a veces dibuja Divisas como texto visible sin nodo clicable.
     * En ese caso pulsa solo el centro de una coincidencia visible y única;
     * nunca usa coordenadas estimadas ni toca Compra por este camino.
     */
    private fun tapUniqueVisibleDivisas(root: AccessibilityNodeInfo): Boolean {
        // BDV ignora ACTION_CLICK en la barra inferior (igual que en Compra).
        // Se envía un toque real en el centro del rótulo "Divisas" de la barra
        // de navegación inferior. Las coordenadas del nodo son de pantalla, las
        // mismas que usa dispatchGesture. Solo se acepta un único "Divisas"
        // ubicado en el 12 % inferior de la pantalla (la barra de pestañas),
        // nunca el encabezado de la hoja Divisas ni textos del historial.
        val display = Point()
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealSize(display)
        if (display.y <= 0) return false
        val matches = mutableListOf<android.graphics.Rect>()
        fun find(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (!node.isEditable && node.isVisibleToUser) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.equals("Divisas", true) || desc.equals("Divisas", true)) {
                    val r = android.graphics.Rect()
                    node.getBoundsInScreen(r)
                    if (!r.isEmpty && r.width() > 2 && r.height() > 2 &&
                        r.centerY() >= (display.y * 0.88f).toInt()) {
                        matches.add(r)
                    }
                }
            }
            for (i in 0 until node.childCount) find(node.getChild(i))
        }
        find(root)
        val unique = matches.distinctBy { it.flattenToString() }
        val prefs = getSharedPreferences("bdv_state", MODE_PRIVATE)
        if (unique.size != 1) {
            prefs.edit().putString(
                "last_service_status",
                if (unique.isEmpty()) "No encuentro la pestaña Divisas en la barra inferior de BDV."
                else "Hay varias pestañas Divisas visibles; no se toca para evitar un error."
            ).apply()
            return false
        }
        val now = System.currentTimeMillis()
        if (now - lastDivisasGestureAt < 1500L) return false
        lastDivisasGestureAt = now
        val bounds = unique.first()
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        val sent = dispatchGesture(gesture, null, null)
        prefs.edit().putString(
            "last_service_status",
            if (sent) "Toque real enviado sobre la pestaña Divisas." else "Android rechazó el toque sobre Divisas."
        ).apply()
        if (!sent) return false
        lastClickedTarget = "Divisas"
        lastNavigationClickAt = now
        startCompraEnableWatch(packageName)
        // Si en 2,5 s no apareció el submenú (Compra/Venta/Retiro), BDV no
        // recibió el toque: liberar el bloqueo para que se vuelva a intentar.
        val expected = packageName
        mainHandler.postDelayed({
            if (!prefs.getBoolean("automation_active", false)) return@postDelayed
            if (!lastClickedTarget.equals("Divisas", true)) return@postDelayed
            val current = rootInActiveWindow ?: return@postDelayed
            val seen = mutableListOf<String>()
            fun collect(n: AccessibilityNodeInfo?) {
                if (n == null || seen.size > 200) return
                n.text?.toString()?.trim()?.lowercase()?.let { if (it.isNotBlank()) seen.add(it) }
                n.contentDescription?.toString()?.trim()?.lowercase()?.let { if (it.isNotBlank()) seen.add(it) }
                for (i in 0 until n.childCount) collect(n.getChild(i))
            }
            collect(current)
            val submenuOpen = seen.contains("venta") && seen.contains("retiro")
            val formOpen = seen.any { it.trimEnd(':') == "monto" || it.trimEnd(':') == "cuenta a debitar" }
            if (!submenuOpen && !formOpen) {
                lastClickedTarget = ""
                lastActionKey = ""
                lastActionScreenSignature = ""
                compraEnableWatchActive = false
                prefs.edit().putString("last_service_status", "BDV no abrió Divisas; reintentando el toque.").apply()
                val ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                ev.packageName = current.packageName ?: expected
                try { onAccessibilityEvent(ev) } finally { ev.recycle() }
            }
        }, 2500L)
        return true
    }

    private fun clickUniqueExactLabel(root: AccessibilityNodeInfo, target: String): Boolean {
        // Resolve text/description matches to their nearest enabled clickable
        // ancestor. Duplicate label nodes that map to the same control count once.
        val candidates = linkedMapOf<String, AccessibilityNodeInfo>()
        fun find(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val textLabel = node.text?.toString()?.trim()?.trimEnd(':').orEmpty()
            val descriptionLabel = node.contentDescription?.toString()?.trim()?.trimEnd(':').orEmpty()
            if (textLabel.equals(target, ignoreCase = true) ||
                descriptionLabel.equals(target, ignoreCase = true)) {
                // A disabled matching node is authoritative: do not climb to an
                // enabled-looking parent and accidentally bypass BDV's grey state.
                if (!node.isVisibleToUser) return
                var candidate: AccessibilityNodeInfo? = node
                var depth = 0
                var nearestClickableFound = false
                while (candidate != null && depth < 7) {
                    if (candidate.isClickable && candidate.isVisibleToUser) {
                        nearestClickableFound = true
                        if (candidate.isEnabled) {
                            val rect = android.graphics.Rect()
                            candidate.getBoundsInScreen(rect)
                            val key = "${candidate.viewIdResourceName.orEmpty()}|${candidate.className}|${rect.flattenToString()}"
                            candidates.putIfAbsent(key, candidate)
                        }
                        // Never bypass a genuinely disabled clickable control.
                        break
                    }
                    candidate = candidate.parent
                    depth++
                }
                // Some BDV layouts mark the text child disabled while its
                // clickable row/container is enabled. Only use the text node
                // itself when no clickable ancestor exists and it is enabled.
                if (!nearestClickableFound && node.isEnabled) {
                    val rect = android.graphics.Rect()
                    node.getBoundsInScreen(rect)
                    val key = "${node.viewIdResourceName.orEmpty()}|${node.className}|${rect.flattenToString()}"
                    if (node.isClickable) candidates.putIfAbsent(key, node)
                }
            }
            for (i in 0 until node.childCount) find(node.getChild(i))
        }
        find(root)
        if (candidates.size == 1) {
            // BDV ignora el clic de accesibilidad en varios controles: enviar un
            // toque real en el centro del control y usar el clic solo de respaldo.
            val node = candidates.values.first()
            val r = android.graphics.Rect()
            node.getBoundsInScreen(r)
            val tapped = !r.isEmpty && r.width() > 0 && r.height() > 0 &&
                sendTap(r.exactCenterX(), r.exactCenterY())
            val clicked = tapped || node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putString("last_service_status", if (clicked) "Toque ejecutado: $target." else "Android rechazó el toque: $target.")
                .apply()
            return clicked
        }
        if (candidates.size > 1) {
            getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                .putString("last_service_status", "Hay varios controles accesibles llamados $target; no se pulsa para evitar un clic equivocado.")
                .apply()
        }

        // If the label exists but its control is outside the visible viewport,
        // scroll its nearest scrollable ancestor instead of issuing blind taps.
        // A subsequent VIEW_SCROLLED/content event will retry the semantic click.
        var scrollRequested = false
        fun reveal(node: AccessibilityNodeInfo?) {
            if (node == null || scrollRequested) return
            val textLabel = node.text?.toString()?.trim()?.trimEnd(':').orEmpty()
            val descriptionLabel = node.contentDescription?.toString()?.trim()?.trimEnd(':').orEmpty()
            if (textLabel.equals(target, ignoreCase = true) ||
                descriptionLabel.equals(target, ignoreCase = true)) {
                var parent: AccessibilityNodeInfo? = node
                var depth = 0
                while (parent != null && depth < 12) {
                    if (parent.isScrollable && parent.isEnabled && parent.isVisibleToUser) {
                        scrollRequested = parent.performAction(
                            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        )
                        if (!scrollRequested) {
                            scrollRequested = parent.performAction(
                                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                            )
                        }
                        if (scrollRequested) return
                    }
                    parent = parent.parent
                    depth++
                }
            }
            for (i in 0 until node.childCount) reveal(node.getChild(i))
        }
        reveal(root)
        return false
    }

    /**
     * Only returns an editable numeric field when its immediate parent also
     * exposes a clear "Monto" label and contains exactly one editable child.
     * Ambiguous layouts are deliberately left untouched.
     */
    private fun findUniquelyLabelledAmountField(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        var hasAmountLabel = false
        val editableChildren = mutableListOf<AccessibilityNodeInfo>()
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (child.isEditable) {
                editableChildren.add(child)
            } else {
                val label = child.text?.toString()?.trim()?.trimEnd(':').orEmpty()
                    .ifBlank { child.contentDescription?.toString()?.trim()?.trimEnd(':').orEmpty() }
                if (label.equals("monto", ignoreCase = true) ||
                    label.matches(Regex("""monto\s*\(usd\)""", RegexOption.IGNORE_CASE))) {
                    hasAmountLabel = true
                }
            }
        }
        if (hasAmountLabel && editableChildren.size == 1) {
            return editableChildren.first()
        }
        for (i in 0 until node.childCount) {
            val found = findUniquelyLabelledAmountField(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun resetNavigationCycle() {
        lastClickedTarget = ""
        lastOcrTapTarget = ""
        lastOcrTapAt = 0L
        lastNavigationClickAt = 0L
        lastActionKey = ""
        lastActionScreenSignature = ""
        restartPending = false
        unexpectedErrorActive = false
        pendingAccountKind = null
    }

    override fun onInterrupt() {
        // Android interrumpió el servicio: al reanudarse no conservar bloqueos
        // de navegación que impidan volver a Divisas -> Compra.
        resetNavigationCycle()
        getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
            .putString("last_service_status", "Servicio de accesibilidad interrumpido. El siguiente START reiniciará la navegación.")
            .apply()
    }
}
