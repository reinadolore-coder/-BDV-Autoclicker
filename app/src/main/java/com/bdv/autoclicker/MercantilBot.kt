package com.bdv.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Calendar
import java.util.Locale

/**
 * Módulo independiente para Mercantil en la web (Chrome).
 * No comparte estado con el flujo de Banco de Venezuela: solo se ejecuta
 * cuando bank_mode = "mercantil". Flujo:
 *  ☰ → Mercado de divisas → Compra de divisas
 *  Paso 1: Dólares + monto → Continuar (espera la hora de disparo si está configurada)
 *  Paso 2: Desde mi cuenta, A mi cuenta, Origen, Motivo → Continuar
 *  Paso 3: Verifica tu operación → Aceptar
 *  Paso 4: Acepto la Declaración Jurada → Aceptar
 *  "Algo ha salido mal…" → Regresar y repetir. "Compra fue exitosa" → detener.
 */
class MercantilBot(private val svc: AccessibilityService, private val handler: Handler) {

    companion object {
        const val MODE_KEY = "bank_mode"
        const val K_AMOUNT = "merc_amount"
        const val K_ACCOUNT = "merc_account"
        const val K_ORIGEN = "merc_origen"
        const val K_MOTIVO = "merc_motivo"
        const val K_HORA = "merc_hora"
        const val CASH_ACCOUNT = "0639"
        const val INTERVENCION_ACCOUNT = "3126"
        const val CASH_MAX_USD = 20.0

        val ORIGENES = listOf(
            "Sueldos y Salarios", "Pago de Proveedores", "Fondos Propios",
            "Honorarios Profesionales", "Cobranzas", "Remesas", "Actividad Comercial", "Otros"
        )
        val MOTIVOS = listOf(
            "Materia Prima", "Mobiliario y Equipos", "Sueldos y Salarios", "Pago de Proveedores",
            "Cancelación de Préstamos", "Ahorro", "Inventario", "Pago de Servicios",
            "Honorarios Profesionales", "Capital de Trabajo", "Otros"
        )

        fun isMercantilMode(p: SharedPreferences) = p.getString(MODE_KEY, "bdv") == "mercantil"

        fun isBrowser(pkg: String): Boolean {
            val p = pkg.lowercase(Locale.ROOT)
            return p.contains("chrome") || p.contains("browser") || p.contains("sbrowser") ||
                p.contains("firefox") || p.contains("opera") || p.contains("emmx") || p.contains("brave")
        }

        fun plain(v: String): String =
            java.text.Normalizer.normalize(v.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .replace('\u00a0', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()

        /** "1.000,50" → 1000.5 ; "20,00" → 20.0 ; "20" → 20.0 */
        fun parseEs(raw: String): Double? {
            val s = raw.replace(Regex("[^0-9,\\.]"), "")
            if (s.isEmpty()) return null
            val normalized = if (s.contains(',')) s.replace(".", "").replace(',', '.') else s
            return normalized.toDoubleOrNull()
        }

        fun formatEs(v: Double): String {
            val cents = Math.round(v * 100)
            val ent = cents / 100
            val dec = (cents % 100).toString().padStart(2, '0')
            val entStr = ent.toString().reversed().chunked(3).joinToString(".").reversed()
            return "$entStr,$dec"
        }

        /** Hora "08:30" o "08:30:00" de hoy en milisegundos; null si no hay hora válida. */
        fun triggerMillis(hora: String?): Long? {
            val parts = hora.orEmpty().trim().split(":").mapNotNull { it.trim().toIntOrNull() }
            if (parts.size < 2) return null
            val (h, m) = parts
            val s = parts.getOrElse(2) { 0 }
            if (h !in 0..23 || m !in 0..59 || s !in 0..59) return null
            return Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m)
                set(Calendar.SECOND, s); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    }

    private data class N(val node: AccessibilityNodeInfo, val text: String, val plain: String, val rect: Rect)

    private var running = false
    private var lastActionAt = 0L
    private var lastActionKey = ""
    private var lastStatus = ""
    private var pendingField: String? = null
    private var pendingFieldAt = 0L
    private var amountAttempt = 0
    private var amountSetAt = 0L
    private var cycles = 0
    private var screen = ""
    private var screenSince = 0L
    private var declTapAt = 0L
    private var lastDumpAt = 0L
    /** Paso 2: campos ya elegidos por el bot y cuántas veces se abrió cada uno. */
    private val p2Chosen = mutableSetOf<String>()
    private val p2Opens = mutableMapOf<String, Int>()
    private var p2DiagAt = 0L
    private var errorSeenAt = 0L
    private var p1DiagAt = 0L

    private fun prefs() = svc.getSharedPreferences("bdv_state", Context.MODE_PRIVATE)

    fun start() {
        if (running) return
        running = true
        handler.post(loop)
    }

    fun reset() {
        lastActionAt = 0L; lastActionKey = ""; lastStatus = ""
        pendingField = null; amountAttempt = 0; amountSetAt = 0L; p2Chosen.clear(); p2Opens.clear()
        cycles = 0; screen = ""; declTapAt = 0L; errorSeenAt = 0L
    }

    private val loop = object : Runnable {
        override fun run() {
            val p = prefs()
            if (!p.getBoolean("automation_active", false) || !isMercantilMode(p)) {
                running = false
                return
            }
            try { step(p) } catch (e: Exception) { status(p, "Mercantil: error leyendo la página (${e.javaClass.simpleName}). Reintentando.") }
            handler.postDelayed(this, 120L)
        }
    }

    private fun status(p: SharedPreferences, msg: String) {
        if (msg == lastStatus) return
        lastStatus = msg
        p.edit().putString("last_service_status", msg).apply()
    }

    private fun dp(v: Int) = (v * svc.resources.displayMetrics.density).toInt()

    // ---------- lectura de la página ----------

    private fun browserRoot(): AccessibilityNodeInfo? {
        val active = svc.rootInActiveWindow
        if (active != null && isBrowser(active.packageName?.toString().orEmpty())) return active
        return try {
            svc.windows.asSequence()
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { it.root }
                .firstOrNull { isBrowser(it.packageName?.toString().orEmpty()) }
        } catch (_: Exception) { null }
    }

    private fun findWebView(n: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? =
        findWebViews(n).firstOrNull()

    /** Chrome puede tener varias vistas web (pestañas, página anterior). Se leen todas. */
    private fun findWebViews(n: AccessibilityNodeInfo?, depth: Int = 0, out: MutableList<AccessibilityNodeInfo> = mutableListOf()): List<AccessibilityNodeInfo> {
        if (n == null || depth > 40) return out
        if (n.className?.toString() == "android.webkit.WebView") { out.add(n); return out }
        for (i in 0 until n.childCount) findWebViews(n.getChild(i), depth + 1, out)
        return out
    }

    private fun collect(root: AccessibilityNodeInfo, out: MutableList<N>, all: MutableList<AccessibilityNodeInfo>) {
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80) return
            all.add(n)
            val t = (n.text?.toString()?.takeIf { it.isNotBlank() }
                ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() })
            // Solo lo que está visible: Chrome deja en la página textos ocultos
            // (menú cerrado, avisos de error viejos) que confundían al bot.
            if (t != null && n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                out.add(N(n, t.trim(), plain(t), r))
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
    }

    // ---------- acciones ----------

    private fun canAct(key: String, gapMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastActionAt < 140L) return false
        if (key == lastActionKey && now - lastActionAt < gapMs) return false
        lastActionKey = key
        lastActionAt = now
        return true
    }

    private fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 50L)).build()
        return svc.dispatchGesture(g, null, null)
    }

    private fun onScreen(r: Rect): Boolean {
        val dm = svc.resources.displayMetrics
        return r.width() > 0 && r.height() > 0 && r.centerY() in dp(60)..(dm.heightPixels - dp(40)) && r.centerX() in 0..dm.widthPixels
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        var d = 0
        while (c != null && d < 6) {
            if (c.isClickable && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            c = c.parent; d++
        }
        val r = Rect(); n.getBoundsInScreen(r)
        if (onScreen(r)) return tap(r.exactCenterX(), r.exactCenterY())
        n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        return false
    }

    private fun enabledDeep(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        var d = 0
        while (c != null && d < 4) { if (!c.isEnabled) return false; c = c.parent; d++ }
        return true
    }

    private fun button(nodes: List<N>, label: String): N? {
        val target = plain(label)
        val matches = nodes.filter { it.plain == target }
        return matches.firstOrNull { enabledDeep(it.node) && onScreen(it.rect) }
            ?: matches.firstOrNull { enabledDeep(it.node) }
    }

    /** Devuelve true solo cuando se envió el toque. */
    private fun pressButton(p: SharedPreferences, nodes: List<N>, label: String, msg: String, gap: Long = 700L): Boolean {
        val b = button(nodes, label) ?: return false
        if (!canAct("btn:$label:$screen", gap)) return false
        click(b.node)
        status(p, msg)
        return true
    }

    // ---------- ciclo principal ----------

    private fun step(p: SharedPreferences) {
        val root = browserRoot() ?: run {
            status(p, "Mercantil: abre Chrome con la página de Mercantil (sesión iniciada).")
            return
        }
        val webs = findWebViews(root)
        val nodes = mutableListOf<N>()
        val all = mutableListOf<AccessibilityNodeInfo>()
        for (w in webs) collect(w, nodes, all)
        if (nodes.size < 3) { nodes.clear(); all.clear(); collect(root, nodes, all) }
        val web = webs.firstOrNull { val r = Rect(); it.getBoundsInScreen(r); r.height() > 0 } ?: root
        if (nodes.isEmpty()) {
            status(p, "Mercantil: Chrome todavía no deja leer la página. Esperando…")
            return
        }
        val joined = nodes.joinToString(" | ") { it.plain }
        fun has(s: String) = joined.contains(s)

        // Indicador "N de 4" del círculo (puede venir como "1 de 4", "1de4" o partido).
        val indicador = Regex("""(?:^|[^0-9])([1-4]) ?de ?4(?:[^0-9]|$)""").find(joined)?.groupValues?.get(1)?.toIntOrNull()
        val newScreen = when {
            has("compra fue exitosa") || (has("listo") && has("exitosa")) -> "exito"
            errorVisible(nodes, indicador) -> "error"
            has("sesion ha expirado") || has("sesion expirada") || has("su sesion ha finalizado") || has("tu sesion ha finalizado") -> "sesion"
            has("saldo insuficiente") || has("fondos insuficientes") -> "saldo"
            indicador == 4 || stepIs(nodes, 4, "declaracion jurada") || has("acepto la declaracion jurada") -> "paso4"
            indicador == 3 || stepIs(nodes, 3, "verifica tu operacion") || has("para ejecutar la operacion, valida") -> "paso3"
            indicador == 2 || stepIs(nodes, 2, "completa los datos") ||
                (has("desde mi cuenta") && has("origen de los fondos")) -> "paso2"
            indicador == 1 || stepIs(nodes, 1, "ingresa el monto a comprar") || has("ingresa el monto a comprar") ||
                has("tipo de moneda") || has("monto a comprar (usd)") -> "paso1"
            else -> "otro"
        }
        if (newScreen != screen) {
            screen = newScreen
            screenSince = System.currentTimeMillis()
            pendingField = null
            p2Chosen.clear(); p2Opens.clear()
            amountAttempt = 0
            amountSetAt = 0L
            declTapAt = 0L
        }

        when (screen) {
            "exito" -> {
                p.edit().putBoolean("automation_active", false).apply()
                status(p, "✅ Mercantil: ¡compra exitosa! Bot detenido.")
            }
            "error" -> {
                if (pressButton(p, nodes, "Regresar", "Mercantil: \"Algo ha salido mal\" → Regresar y repetir (intento ${cycles + 1}).", 900L)) cycles++
            }
            "sesion" -> {
                p.edit().putBoolean("automation_active", false).apply()
                status(p, "Mercantil: la sesión expiró. Inicia sesión otra vez y pulsa START.")
            }
            "saldo" -> {
                p.edit().putBoolean("automation_active", false).apply()
                status(p, "Mercantil: saldo insuficiente. Bot detenido; revisa el monto.")
            }
            "paso4" -> paso4(p, nodes, all)
            "paso3" -> pressButton(p, nodes, "Aceptar", "Mercantil paso 3: Verifica tu operación → Aceptar.")
            "paso2" -> paso2(p, nodes)
            "paso1" -> paso1(p, nodes, all)
            else -> {
                // Si no reconozco la pantalla por más de 3 s, dejo en el registro
                // los textos que veo para poder corregirlo.
                val now = System.currentTimeMillis()
                if (now - screenSince > 3000L && now - lastDumpAt > 15000L) {
                    lastDumpAt = now
                    val muestra = nodes.filter { onScreen(it.rect) }.map { it.text.replace(Regex("\\s+"), " ").take(30) }
                        .distinct().take(14).joinToString(" · ")
                    BotLog.add(p, "Mercantil: pantalla no reconocida. Veo: $muestra")
                }
                navegar(p, nodes, web)
            }
        }
    }

    /** "Algo ha salido mal" de verdad: el aviso y Regresar se ven en pantalla. Si a la vez
     *  se ve un formulario de los pasos (el paso tiene su propio botón Regresar), solo se
     *  toma como error cuando sigue igual más de 2,5 s; así no se sale del paso por un
     *  texto que Chrome deja en la página. */
    private fun errorVisible(nodes: List<N>, indicador: Int?): Boolean {
        val aviso = nodes.any { it.plain.contains("algo ha salido mal") && onScreen(it.rect) }
        val regresar = nodes.any { it.plain == "regresar" && onScreen(it.rect) }
        if (!aviso || !regresar) { errorSeenAt = 0L; return false }
        val formulario = indicador != null || nodes.any {
            onScreen(it.rect) && (it.plain == "datos de la compra" || it.plain.startsWith("monto a comprar") ||
                it.plain == "desde mi cuenta" || it.plain == "tipo de moneda")
        }
        if (!formulario) return true
        val now = System.currentTimeMillis()
        if (errorSeenAt == 0L) errorSeenAt = now
        return now - errorSeenAt > 2500L
    }

    /** Paso actual por el indicador "N de 4" o por el título exacto (no por "Siguiente paso: …"). */
    private fun stepIs(nodes: List<N>, n: Int, title: String): Boolean =
        nodes.any { it.plain == "$n de 4" || it.plain.startsWith("$n de 4 ") } ||
            nodes.any { it.plain == title }

    private fun targetAmount(p: SharedPreferences): Double? {
        val v = parseEs(p.getString(K_AMOUNT, "").orEmpty())?.takeIf { it > 0 } ?: return null
        return if (p.getString(K_ACCOUNT, INTERVENCION_ACCOUNT) == CASH_ACCOUNT) minOf(v, CASH_MAX_USD) else v
    }

    private fun navegar(p: SharedPreferences, nodes: List<N>, web: AccessibilityNodeInfo) {
        if (nodes.any { it.plain == "contrasena" || it.plain.startsWith("ingresa tu contrasena") }) {
            status(p, "Mercantil: inicia sesión; el bot sigue esperando.")
            return
        }
        // Ya estoy dentro de Compra de divisas (solo cargando): no volver a tocar
        // el título de la página como si fuera la opción del menú.
        if (nodes.any { it.plain == "datos de la compra" || it.plain == "borrar datos" || it.plain.startsWith("selecciona el tipo de moneda") }) {
            status(p, "Mercantil: en Compra de divisas, esperando que cargue el paso 1.")
            return
        }
        val menuAbierto = nodes.any { it.plain == "venta de divisas" && onScreen(it.rect) } ||
            nodes.any { it.plain == "envio de fondos" && onScreen(it.rect) }
        // La opción del menú está junto a "Venta de divisas"; el título de la página no.
        val venta = nodes.firstOrNull { it.plain == "venta de divisas" && onScreen(it.rect) }
        val compra = nodes.filter { it.plain == "compra de divisas" && onScreen(it.rect) }
            .minByOrNull { if (venta == null) 0 else kotlin.math.abs(it.rect.centerY() - venta.rect.centerY()) }
        if (compra != null && menuAbierto) {
            if (canAct("nav:compra", 900L)) { click(compra.node); status(p, "Mercantil: menú → Compra de divisas.") }
            return
        }
        val mercado = nodes.firstOrNull { it.plain == "mercado de divisas" && onScreen(it.rect) }
        if (mercado != null) {
            if (canAct("nav:mercado", 900L)) { click(mercado.node); status(p, "Mercantil: menú → Mercado de divisas.") }
            return
        }
        if (!canAct("nav:menu", 1500L)) return
        val menu = nodes.firstOrNull {
            (it.plain == "menu" || it.plain == "abrir menu" || it.plain.contains("menu principal") || it.plain == "toggle navigation") &&
                it.rect.centerX() < svc.resources.displayMetrics.widthPixels / 3
        }
        if (menu != null) {
            click(menu.node)
        } else {
            val r = Rect(); web.getBoundsInScreen(r)
            tap((r.left + dp(24)).toFloat(), (r.top + dp(26)).toFloat())
        }
        status(p, "Mercantil: abriendo el menú ☰.")
    }

    private fun paso1(p: SharedPreferences, nodes: List<N>, all: List<AccessibilityNodeInfo>) {
        val target = targetAmount(p) ?: run {
            status(p, "Mercantil: falta el monto en la app del bot. Bot en espera.")
            return
        }
        // 1. Tipo de moneda: Dólares
        val usdLabel = nodes.any { it.plain.startsWith("monto a comprar (usd)") }
        if (!usdLabel) {
            val dol = nodes.firstOrNull { (it.plain.endsWith("dolares") || it.plain.contains("dolares")) && it.plain.length < 20 && onScreen(it.rect) }
                ?: nodes.firstOrNull { it.plain.contains("dolares") && it.plain.length < 20 }
            if (dol == null) {
                status(p, "Mercantil paso 1: no encuentro el botón Dólares todavía.")
                p1Diag(p, nodes)
                return
            }
            if (canAct("p1:dolares", 800L)) {
                // Tocar el botón por su centro en pantalla: en la web el texto
                // no siempre es el elemento que recibe el clic.
                val r = dol.rect
                if (onScreen(r)) tap(r.exactCenterX(), r.exactCenterY()) else click(dol.node)
                status(p, "Mercantil paso 1: tocando Dólares.")
            }
            return
        }
        // 2. Monto
        val field = all.filter { it.isEditable && it.isVisibleToUser }.let { eds ->
            val label = nodes.firstOrNull { it.plain.startsWith("monto a comprar (usd)") }
            if (label == null || eds.size <= 1) eds.firstOrNull()
            else eds.minByOrNull { val r = Rect(); it.getBoundsInScreen(r); kotlin.math.abs(r.top - label.rect.bottom) }
        } ?: run {
            status(p, "Mercantil paso 1: no encuentro la casilla Monto a comprar.")
            p1Diag(p, nodes)
            return
        }
        val current = parseEs(field.text?.toString().orEmpty())
        val ok = current != null && kotlin.math.abs(current - target) < 0.005
        if (!ok) {
            val now = System.currentTimeMillis()
            if (now - amountSetAt < 450L) return
            val variants = listOf(formatEs(target), formatEs(target).replace(".", ""), target.toLong().toString().takeIf { target % 1.0 == 0.0 } ?: formatEs(target))
            val text = variants[amountAttempt % variants.size]
            if (amountAttempt == 0 || amountAttempt % 4 == 3) click(field)
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val usePaste = amountAttempt >= 3 && amountAttempt % 2 == 1
            if (usePaste) {
                // Plan B: si la web no acepta el texto puesto directamente,
                // se borra la casilla y se pega el monto desde el portapapeles.
                try {
                    val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("monto", text))
                    field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    })
                    field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                } catch (_: Exception) { }
            } else {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                }
                field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            amountAttempt++
            amountSetAt = now
            status(p, "Mercantil paso 1: escribiendo monto $text USD${if (usePaste) " (pegando)" else ""} · intento $amountAttempt; la casilla tenía «${field.text ?: ""}».")
            return
        }
        // 3. Hora de disparo
        val trigger = triggerMillis(p.getString(K_HORA, ""))
        val now = System.currentTimeMillis()
        if (trigger != null && now < trigger) {
            val faltan = (trigger - now) / 1000
            status(p, "Mercantil: listo en paso 1 con ${formatEs(target)} USD. Disparo a las ${p.getString(K_HORA, "")} (faltan ${faltan / 60} min ${faltan % 60} s).")
            return
        }
        if (!pressButton(p, nodes, "Continuar", "Mercantil paso 1: ${formatEs(target)} USD → Continuar.", 600L)) {
            if (button(nodes, "Continuar") == null)
                status(p, "Mercantil paso 1: monto ${formatEs(target)} escrito, pero Continuar sigue gris.")
        }
    }

    private fun p1Diag(p: SharedPreferences, nodes: List<N>) {
        val now = System.currentTimeMillis()
        if (now - screenSince < 3000L || now - p1DiagAt < 15000L) return
        p1DiagAt = now
        val muestra = nodes.filter { onScreen(it.rect) }.map { it.text.replace(Regex("\\s+"), " ").take(30) }
            .distinct().take(14).joinToString(" · ")
        BotLog.add(p, "Mercantil paso 1, veo: $muestra")
    }

    private fun paso2(p: SharedPreferences, nodes: List<N>) {
        val account = p.getString(K_ACCOUNT, INTERVENCION_ACCOUNT).orEmpty()
        val other = if (account == CASH_ACCOUNT) INTERVENCION_ACCOUNT else CASH_ACCOUNT
        val origen = p.getString(K_ORIGEN, "").orEmpty()
        val motivo = p.getString(K_MOTIVO, "").orEmpty()
        if (origen.isBlank() || motivo.isBlank()) {
            status(p, "Mercantil: elige Origen de los fondos y Motivo en la app del bot.")
            return
        }
        val labels = listOf("desde mi cuenta", "a mi cuenta", "origen de los fondos", "motivo de la compra")
        // Se prefiere el rótulo visible en pantalla; Chrome puede repetir el texto en otras capas.
        val labelNodes = labels.associateWith { l ->
            val m = nodes.filter { it.plain == l }
            m.firstOrNull { onScreen(it.rect) } ?: m.firstOrNull()
        }
        val labelTops = labelNodes.values.filterNotNull().map { it.rect.top }.sorted()

        /** Textos que hay entre este rótulo y el siguiente (la casilla del campo). */
        fun band(l: String): List<N> {
            val lab = labelNodes[l] ?: return emptyList()
            val nextTop = labelTops.firstOrNull { it > lab.rect.top + dp(4) } ?: (lab.rect.bottom + dp(90))
            val bottom = minOf(nextTop, lab.rect.bottom + dp(90))
            return nodes.filter {
                it !== lab && it.plain !in labels && it.plain != "buscar..." && it.plain != "buscar" &&
                    it.rect.centerY() > lab.rect.bottom - dp(2) && it.rect.top < bottom
            }
        }
        fun valueOf(l: String): N? = band(l).filter { !it.plain.startsWith("bs.") && !it.plain.startsWith("usd.") }
            .minByOrNull { it.rect.top }

        fun valueOk(l: String, v: String): Boolean = when (l) {
            "desde mi cuenta" -> v.contains("corriente") || v.contains("ahorro") || v.contains("••••") || v.contains("****")
            "a mi cuenta" -> v.contains(account) || (!v.contains(other) && (v.contains("usd") || v.contains("extranjera")))
            "origen de los fondos" -> v.contains(plain(origen))
            else -> v.contains(plain(motivo))
        }
        fun done(l: String): Boolean {
            val b = band(l)
            if (b.any { valueOk(l, it.plain) }) return true
            if (b.any { it.plain.startsWith("selecciona") }) return false
            // Ya lo elegí en esta pantalla, o lo abrí 3 veces: no insistir (evita el bucle).
            return l in p2Chosen || (p2Opens[l] ?: 0) >= 3
        }

        fun optionMatches(l: String, n: N): Boolean = when (l) {
            "desde mi cuenta" -> n.plain.contains("corriente")
            "a mi cuenta" -> n.plain.contains(account)
            "origen de los fondos" -> n.plain == plain(origen)
            else -> n.plain == plain(motivo)
        }

        val pf = pendingField
        if (pf != null) {
            val valueRects = labels.mapNotNull { valueOf(it)?.rect }
            val opt = nodes.firstOrNull { n -> optionMatches(pf, n) && valueRects.none { it == n.rect } }
            if (opt != null) {
                if (canAct("p2:opt:$pf", 500L)) {
                    click(opt.node)
                    p2Chosen.add(pf)
                    status(p, "Mercantil paso 2: ${pf.replaceFirstChar { it.uppercase() }} → ${opt.text}.")
                    pendingField = null
                }
                return
            }
            if (System.currentTimeMillis() - pendingFieldAt < 1800L) return
            pendingField = null
        }

        for (l in labels) {
            if (done(l)) continue
            val target = valueOf(l) ?: labelNodes[l] ?: continue
            if (canAct("p2:open:$l", 900L)) {
                val ok = click(target.node)
                if (!ok && valueOf(l) == null) {
                    val r = labelNodes[l]!!.rect
                    tap(r.exactCenterX(), (r.bottom + dp(18)).toFloat())
                }
                p2Opens[l] = (p2Opens[l] ?: 0) + 1
                pendingField = l
                pendingFieldAt = System.currentTimeMillis()
                status(p, "Mercantil paso 2: abriendo ${l.replaceFirstChar { it.uppercase() }} (vez ${p2Opens[l]}).")
            }
            return
        }
        if (!pressButton(p, nodes, "Continuar", "Mercantil paso 2: datos completos → Continuar.", 900L)) {
            val now = System.currentTimeMillis()
            if (button(nodes, "Continuar") == null && now - p2DiagAt > 5000L) {
                p2DiagAt = now
                status(p, "Mercantil paso 2: datos completos, pero no encuentro Continuar activo.")
            }
        }
    }

    private fun paso4(p: SharedPreferences, nodes: List<N>, all: List<AccessibilityNodeInfo>) {
        val now = System.currentTimeMillis()
        val box = all.firstOrNull { it.isCheckable }
        val label = nodes.firstOrNull { it.plain == "acepto la declaracion jurada" }
        val aceptarListo = button(nodes, "Aceptar") != null
        val necesitaMarcar = if (box != null) !box.isChecked
            else declTapAt == 0L || (!aceptarListo && now - declTapAt > 2500L)
        if (necesitaMarcar) {
            if (now - declTapAt < 800L) return
            val target = box ?: label?.node ?: return
            click(target)
            declTapAt = now
            status(p, "Mercantil paso 4: marcando \"Acepto la Declaración Jurada\".")
            return
        }
        pressButton(p, nodes, "Aceptar", "Mercantil paso 4: Declaración Jurada → Aceptar.", 700L)
    }
}
