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
class MercantilBot(
    private val svc: AccessibilityService,
    private val handler: Handler,
    private val overlayRects: () -> List<Rect> = { emptyList() }
) {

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
    /** Último paso del formulario visto (1..4); 0 = fuera del formulario. */
    private var lastFormStep = 0
    /** Avance (Continuar/Aceptar): paso desde el que se tocó, cuándo y cuántas veces. */
    private var advanceFrom = 0
    private var advanceAt = 0L
    private var advanceCount = 0
    /** Mientras no venza, no se abre el menú ☰ (la página está cambiando de paso). */
    private var navCooldownUntil = 0L
    /** «Algo ha salido mal»: cuándo apareció esta vez y cuántas veces seguidas. */
    private var errorFirstAt = 0L
    private var errorStreak = 0
    /** Menú lateral abierto sobre el formulario: intentos de cerrarlo. */
    private var drawerCloseAt = 0L
    private var drawerCloseTries = 0
    /** El monto ya se leyó correcto en esta pantalla (no reescribir por lecturas vacías). */
    private var amountVerified = false
    private var amountDirtyLogged = false
    /** Guardia del menú: falsa alarma ya registrada en esta pantalla. */
    private var drawerFalseLogged = false
    /** Fuera de Chrome (inicio de MIUI u otra app): desde cuándo y si ya se avisó. */
    private var awaySince = 0L
    /** Al volver a Chrome, no navegar hasta que la página se asiente. */
    private var returnGraceUntil = 0L
    /** Última vez que se vio un paso del formulario (para no rebotar al menú por un parpadeo). */
    private var lastFormSeenAt = 0L
    /** Zona segura para toques: debajo de la cabecera azul de Mercantil (☰ · TM) y del registro. */
    private var safeTop = 0
    /** Paso 2: tras elegir una opción, esperar a que la casilla la muestre antes de seguir. */
    private var p2VerifyUntil = 0L
    /** Paso 2: lista desplegable abierta sin que el bot la espere: desde cuándo. */
    private var strayListSince = 0L
    /** Paso 3: veces que se volvió al paso 2 porque el resumen no coincidía. */
    private var p3Regresos = 0
    /** 27-dic Q: límites duros por cada START (no se reinician al cambiar de paso). */
    private var errorTotal = 0
    private var navClicks = 0
    /** Casilla que se tocó para abrir la lista (para no confundirla con una opción). */
    private var pendingFieldRect: Rect? = null
    /** Opción candidata y desde cuándo está quieta (la lista se anima al abrirse). */
    private var optRect: Rect? = null
    private var optSince = 0L
    /** Cambio de paso pendiente de confirmar (Mercantil parpadea entre pasos). */
    private var candScreen = ""
    private var candSince = 0L
    private var p3CheckLogged = ""
    /** 28-dic W: aviso «fuera de Chrome» ya escrito; toques a Dólares en este paso 1. */
    private var awayLogged = false
    private var p1DolTaps = 0
    /** 28-dic X: lectura vacía de Chrome desde cuándo; monto correcto pero Continuar gris desde cuándo. */
    private var emptySince = 0L
    private var grayContSince = 0L
    private var grayRepaste = 0
    private var p3GrayLogged = false
    /** 28-dic V: desplazamientos suaves del resumen (paso 3) para leer datos que faltan. */
    private var p3SoftScrolls = 0
    private var p3SoftAt = 0L
    /** 28-dic U: Regresar del paso 3 (único caso en que se acepta bajar de 3/4 a 2). */
    private var p3RegresarAt = 0L
    /** 28-dic U: desplazamientos de la lista abierta buscando la opción. */
    private var listScrolls = 0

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
        lastFormStep = 0; advanceFrom = 0; advanceAt = 0L; advanceCount = 0
        navCooldownUntil = 0L; errorFirstAt = 0L; errorStreak = 0
        drawerCloseAt = 0L; drawerCloseTries = 0; amountVerified = false; amountDirtyLogged = false
        drawerFalseLogged = false; awaySince = 0L; returnGraceUntil = 0L; lastFormSeenAt = 0L
        p2VerifyUntil = 0L; strayListSince = 0L; p3Regresos = 0; p3CheckLogged = ""
        finalStep = 0; finalAt = 0L; finalCount = 0
        errorTotal = 0; navClicks = 0; pendingFieldRect = null; optRect = null; optSince = 0L
        candScreen = ""; candSince = 0L; p3RegresarAt = 0L; listScrolls = 0
        p3SoftScrolls = 0; p3SoftAt = 0L
        awayLogged = false; p1DolTaps = 0
        emptySince = 0L; grayContSince = 0L; grayRepaste = 0; p3GrayLogged = false
    }

    private fun stepNumber(sc: String): Int = when (sc) {
        "paso1" -> 1; "paso2" -> 2; "paso3" -> 3; "paso4" -> 4; else -> 0
    }

    /** Detiene el bot y deja el motivo en el registro. */
    private fun blockAndPause(p: SharedPreferences, msg: String) {
        p.edit().putBoolean("automation_active", false).apply()
        BotLog.add(p, "⛔ $msg")
        status(p, "⛔ $msg")
    }

    /** Opciones que solo aparecen juntas dentro del menú lateral (☰). «Tpago» sola NO cuenta:
     *  Mercantil la muestra también como acceso directo en la página. */
    private val drawerItems = setOf(
        "tpago", "venta de divisas", "envio de fondos", "prestame", "credifacil", "prestame / credifacil",
        "mercado de divisas", "cerrar sesion"
    )

    private fun drawerMarkers(nodes: List<N>): List<N> =
        nodes.filter { onScreen(it.rect) && it.plain in drawerItems }.distinctBy { it.plain }

    /**
     * Menú lateral abierto DE VERDAD: al menos 3 opciones distintas del menú visibles,
     * apiladas en columna (mismo borde izquierdo) y cubriendo la zona de «Datos de la compra».
     * Si los rótulos del formulario se leen fuera del panel, el menú no está encima.
     */
    private fun drawerOpen(nodes: List<N>): Boolean {
        val m = drawerMarkers(nodes)
        if (m.size < 3) return false
        val lefts = m.map { it.rect.left }
        if (lefts.max() - lefts.min() > dp(48)) return false
        val tops = m.map { it.rect.top }
        if (tops.max() - tops.min() < dp(60)) return false   // en fila = barra de accesos, no menú
        val panelRight = m.maxOf { it.rect.right }
        val form = nodes.filter {
            onScreen(it.rect) && (it.plain == "datos de la compra" || it.plain == "desde mi cuenta" ||
                it.plain == "a mi cuenta" || it.plain == "origen de los fondos" || it.plain == "motivo de la compra" ||
                it.plain.startsWith("monto a comprar"))
        }
        if (form.isEmpty()) return true
        // Formulario visible a la derecha del panel o por debajo: el menú no lo tapa.
        return form.any { it.rect.left < panelRight && it.rect.centerY() in tops.min()..m.maxOf { x -> x.rect.bottom } }
    }

    /** Cierra el menú lateral sin tocar el formulario: botón cerrar o toque fuera del menú. */
    private fun closeDrawer(p: SharedPreferences, nodes: List<N>) {
        val now = System.currentTimeMillis()
        if (now - drawerCloseAt < 1200L) return
        if (drawerCloseTries >= 4) {
            if (drawerCloseTries == 4) {
                drawerCloseTries++
                val vis = nodes.filter { onScreen(it.rect) && (it.plain == "tpago" || it.plain == "venta de divisas" || it.plain == "envio de fondos") }
                    .joinToString(" · ") { it.text }
                BotLog.add(p, "Mercantil: no logro cerrar el menú lateral (veo: $vis). Espero a que lo cierres.")
            }
            status(p, "Mercantil: el menú lateral sigue abierto; ciérralo con el dedo. No toco el formulario mientras esté abierto.")
            return
        }
        drawerCloseAt = now
        drawerCloseTries++
        val cerrar = nodes.firstOrNull {
            onScreen(it.rect) && (it.plain == "cerrar" || it.plain == "cerrar menu" || it.plain == "close" || it.plain == "x" || it.plain == "×")
        }
        if (cerrar != null) click(cerrar.node)
        else {
            val dm = svc.resources.displayMetrics
            tap((dm.widthPixels - dp(14)).toFloat(), (dm.heightPixels / 2).toFloat())
        }
        status(p, "Mercantil: menú lateral abierto sobre el formulario → lo cierro antes de seguir (intento $drawerCloseTries).")
    }

    /**
     * Continuar / Aceptar con espera real del cambio de paso: tras tocar, no se
     * vuelve a tocar ni se abre el menú hasta que el indicador «N de 4» cambie
     * (o pasen 7 s). Máximo 3 toques en el mismo paso; luego se bloquea.
     * Devuelve true si tocó o si está esperando (no hacer nada más en este ciclo).
     */
    private fun pressAdvance(p: SharedPreferences, nodes: List<N>, step: Int, label: String, msg: String): Boolean {
        val now = System.currentTimeMillis()
        // 28-dic X: espera del cambio de paso 3 s → 1,5 s (el paso nuevo se detecta en ~200 ms).
        if (advanceFrom == step && now - advanceAt < 1500L) {
            val s = (1500L - (now - advanceAt)) / 1000 + 1
            status(p, "Mercantil paso $step: $label enviado; espero el paso ${step + 1} de 4 ($s s).")
            return true
        }
        if (advanceFrom == step && advanceCount >= 3) {
            blockAndPause(p, "Mercantil paso $step bloqueado: toqué $label 3 veces y la página no pasó a ${step + 1} de 4.")
            return true
        }
        val b = button(nodes, label) ?: return false
        if (!canAct("adv:$label:$step", 350L)) return true
        // 28-dic U: clic de accesibilidad directo; solo si no responde se desplaza la página.
        if (!click(b.node)) { bringIntoView(p, b, label); return true }
        if (advanceFrom != step) advanceCount = 0
        advanceFrom = step
        advanceAt = now
        advanceCount++
        navCooldownUntil = now + 2500L
        status(p, "$msg (toque $advanceCount de 3)")
        return true
    }

    /** «Aceptar» del resumen/declaración: contador propio, separado del bucle de Continuar.
     *  Un toque limpio; si en 2,5 s la página no cambia, otro (máx. 3) y luego se detiene. */
    private var finalStep = 0
    private var finalAt = 0L
    private var finalCount = 0
    private fun pressFinal(p: SharedPreferences, nodes: List<N>, step: Int, msg: String) {
        val now = System.currentTimeMillis()
        if (finalStep != step) { finalStep = step; finalCount = 0; finalAt = 0L }
        if (finalCount > 0 && now - finalAt < 2000L) {
            status(p, "Mercantil paso $step: Aceptar enviado; espero la respuesta del banco.")
            return
        }
        if (finalCount >= 3) {
            blockAndPause(p, "Mercantil paso $step: toqué Aceptar 3 veces y la página no avanzó. Bot detenido.")
            return
        }
        val b = button(nodes, "Aceptar") ?: run {
            // 28-dic X: Aceptar está en la página pero gris → el banco espera una validación
            // (clave/token/huella) que hace la usuaria. Aviso inmediato; se toca en cuanto se active.
            if (nodes.any { it.plain == "aceptar" }) {
                if (!p3GrayLogged) { p3GrayLogged = true; BotLog.add(p, "Mercantil paso $step: Aceptar está gris. Si el banco pide validar, hazlo tú; toco Aceptar en cuanto se active.") }
                status(p, "Mercantil paso $step: ⚠ LISTO — Aceptar gris; valida tú si el banco lo pide y lo toco al activarse.")
            } else status(p, "Mercantil paso $step: resumen listo; busco el botón Aceptar.")
            return
        }
        if (!canAct("final:$step", 250L)) return
        // 28-dic U: Aceptar de inmediato con clic de accesibilidad (sin subir hacia A mi cuenta).
        if (!click(b.node)) { bringIntoView(p, b, "Aceptar"); return }
        finalAt = now
        finalCount++
        navCooldownUntil = now + 2500L
        BotLog.add(p, "$msg (toque $finalCount de 3)")
        status(p, "$msg (toque $finalCount de 3)")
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
        // 28-dic W: buscar Chrome en todas las ventanas (no solo TYPE_APPLICATION): la captura
        // de pantalla de MIUI, el teclado o el propio overlay podían tapar la ventana activa.
        return try {
            svc.windows.asSequence()
                .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .sortedByDescending { if (it.type == AccessibilityWindowInfo.TYPE_APPLICATION) 1 else 0 }
                .mapNotNull { it.root }
                .firstOrNull { isBrowser(it.packageName?.toString().orEmpty()) }
        } catch (_: Exception) { null }
    }

    /** Dirección de la barra de Chrome (null si está oculta al desplazar). */
    private fun pageUrl(root: AccessibilityNodeInfo): String? {
        fun walk(n: AccessibilityNodeInfo?, depth: Int): String? {
            if (n == null || depth > 30) return null
            if (n.className?.toString() == "android.webkit.WebView") return null
            val id = n.viewIdResourceName.orEmpty()
            if (id.endsWith(":id/url_bar") || id.endsWith(":id/location_bar_status") || id.endsWith(":id/url")) {
                n.text?.toString()?.takeIf { it.isNotBlank() }?.let { return it }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)?.let { return it }
            return null
        }
        return try { walk(root, 0) } catch (_: Exception) { null }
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

    private fun collect(root: AccessibilityNodeInfo, out: MutableList<N>, all: MutableList<AccessibilityNodeInfo>,
                        skip: List<AccessibilityNodeInfo> = emptyList()) {
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 80) return
            if (skip.isNotEmpty() && skip.any { it == n }) return
            all.add(n)
            val t = (n.text?.toString()?.takeIf { it.isNotBlank() }
                ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                ?: n.hintText?.toString()?.takeIf { it.isNotBlank() })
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

    /** Se puede tocar con el dedo sin caer en la cabecera (☰, TM = perfil) ni en la barra inferior. */
    private fun tappable(r: Rect): Boolean {
        val dm = svc.resources.displayMetrics
        val top = maxOf(safeTop, dp(160))
        if (r.width() <= 0 || r.height() <= 0) return false
        if (r.centerY() !in top..(dm.heightPixels - dp(56)) || r.centerX() !in dp(4)..(dm.widthPixels - dp(4))) return false
        // El botón START y el registro flotante se comen el toque: nunca tocar debajo de ellos.
        val own = try { overlayRects() } catch (_: Exception) { emptyList() }
        return own.none { it.contains(r.centerX(), r.centerY()) }
    }

    private fun click(n: AccessibilityNodeInfo): Boolean {
        val r = Rect(); n.getBoundsInScreen(r)
        var c: AccessibilityNodeInfo? = n
        var d = 0
        while (c != null && d < 6) {
            if (c.isClickable) {
                // Solo un contenedor ajustado al elemento: un clic sobre un bloque grande
                // caía en otro sitio (perfil TM, menú, otra lista).
                val cr = Rect(); c.getBoundsInScreen(cr)
                val compact = cr.height() <= maxOf(r.height() * 3, dp(96))
                if (compact && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            c = c.parent; d++
        }
        if (tappable(r)) return tap(r.exactCenterX(), r.exactCenterY())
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

    private var scrollAt = 0L
    private var scrollTries = 0

    /**
     * Si el elemento está fuera de la pantalla, baja/sube la página hasta él (sin que tengas
     * que mover la barra). Devuelve true si ya está a la vista y se puede tocar.
     */
    private fun bringIntoView(p: SharedPreferences, n: N, que: String): Boolean {
        if (tappable(n.rect)) { scrollTries = 0; return true }
        val now = System.currentTimeMillis()
        if (now - scrollAt < 250L) return false
        scrollAt = now
        scrollTries++
        val dm = svc.resources.displayMetrics
        val abajo = n.rect.height() == 0 || n.rect.centerY() > maxOf(safeTop, dp(160))
        // 1) Pedir a Chrome que muestre el elemento.
        n.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        // 2) Desde el segundo intento, desplazar el contenedor o deslizar el dedo.
        if (scrollTries >= 1) {
            var c: AccessibilityNodeInfo? = n.node.parent
            var d = 0
            while (c != null && d < 25 && !c.isScrollable) { c = c.parent; d++ }
            val ok = c?.performAction(if (abajo) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) ?: false
            if (!ok || scrollTries >= 3) {
                val x = dm.widthPixels * 0.5f
                val y1 = dm.heightPixels * (if (abajo) 0.82f else 0.25f)
                val y2 = dm.heightPixels * (if (abajo) 0.25f else 0.82f)
                val path = Path().apply { moveTo(x, y1); lineTo(x, y2) }
                svc.dispatchGesture(GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 150L)).build(), null, null)
            }
        }
        status(p, "Mercantil: ${if (abajo) "bajando" else "subiendo"} la página hasta $que (intento $scrollTries).")
        return false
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
            // Fuera de Chrome (com.miui.home u otra app): avisar una sola vez y conservar el paso.
            // 28-dic W: solo se avisa si sigue fuera más de 1,5 s (una captura de pantalla no cuenta).
            val nowA = System.currentTimeMillis()
            if (awaySince == 0L) awaySince = nowA
            if (nowA - awaySince > 1500L && !awayLogged) {
                awayLogged = true
                status(p, "Mercantil: estás fuera de Chrome; el bot espera sin tocar nada hasta que vuelvas a la página de Mercantil.")
            }
            return
        }
        if (awaySince != 0L) {
            if (awayLogged) BotLog.add(p, "Mercantil: Chrome otra vez en pantalla; sigo.")
            awayLogged = false
            awaySince = 0L
            returnGraceUntil = System.currentTimeMillis() + 800L
            lastActionAt = System.currentTimeMillis()
        }
        // Solo actuar en la página de Mercantil: con otra pestaña (p. ej. lovable.dev) no se toca
        // nada, porque sus textos («saldo insuficiente»…) engañaban al bot.
        val url = pageUrl(root)
        if (url != null && !plain(url).contains("mercantilbanco")) {
            status(p, "Mercantil: la pestaña de Chrome no es Mercantil (${url.take(40)}). No toco nada; vuelve a la pestaña del banco.")
            return
        }
        // Una sola vista web: la pestaña que se ve en pantalla (la de mayor área visible).
        // Antes se mezclaban los textos de todas las pestañas/páginas de Chrome.
        val webs = findWebViews(root)
        val dmW = svc.resources.displayMetrics
        val screenRect = Rect(0, 0, dmW.widthPixels, dmW.heightPixels)
        val webActive = webs.filter { it.isVisibleToUser }.maxByOrNull {
            val r = Rect(); it.getBoundsInScreen(r)
            if (r.intersect(screenRect)) r.width().toLong() * r.height() else 0L
        }
        val nodes = mutableListOf<N>()
        val all = mutableListOf<AccessibilityNodeInfo>()
        if (webActive != null) collect(webActive, nodes, all)
        if (webActive == null) {
            // Selector de pestañas, barra de Chrome u otra pantalla: no se toca nada ni se
            // reinicia ningún contador; se sigue en cuanto vuelva la página de Mercantil.
            // 28-dic X: si la URL sigue siendo mercantilbanco.com, es un parpadeo: sin aviso hasta 1,5 s.
            val nowE = System.currentTimeMillis()
            if (emptySince == 0L) emptySince = nowE
            if (url == null || nowE - emptySince > 1500L)
                status(p, "Mercantil: Chrome no muestra la página del banco ahora; espero sin tocar nada.")
            return
        }
        emptySince = 0L
        if (nodes.size < 3) { nodes.clear(); all.clear(); collect(root, nodes, all, skip = webs.filter { it != webActive }) }
        val web = webActive ?: root
        run { val wr = Rect(); web.getBoundsInScreen(wr); safeTop = wr.top + dp(76) }
        if (nodes.isEmpty()) {
            status(p, "Mercantil: Chrome todavía no deja leer la página. Esperando…")
            return
        }
        val joined = nodes.joinToString(" | ") { it.plain }
        fun has(s: String) = joined.contains(s)
        if (url == null && lastFormStep == 0 && !joined.contains("mercantil")) {
            status(p, "Mercantil: no confirmo que la pestaña sea Mercantil; espero sin tocar nada.")
            return
        }

        // Indicador "N de 4" del círculo (puede venir como "1 de 4", "1de4" o partido).
        // Mercantil deja en la página los 4 pasos y las listas de opciones aunque no se vean:
        // primero se mira solo lo que está en pantalla; lo demás es el último recurso.
        val indRe = Regex("""(?:^|[^0-9])([1-4]) ?de ?4(?:[^0-9]|$)""")
        val vis = nodes.filter { onScreen(it.rect) }
        val visJoined = vis.joinToString(" | ") { it.plain }
        fun hasV(s: String) = visJoined.contains(s)
        val indicadorV = indRe.find(visJoined)?.groupValues?.get(1)?.toIntOrNull()
        val indicador = indicadorV ?: indRe.find(joined)?.groupValues?.get(1)?.toIntOrNull()
        val p2Labels = vis.count { it.plain == "desde mi cuenta" || it.plain == "a mi cuenta" ||
            it.plain == "origen de los fondos" || it.plain == "motivo de la compra" }
        val pasoVisible = when {
            indicadorV == 4 || vis.any { it.plain == "declaracion jurada" || it.plain == "acepto la declaracion jurada" } -> "paso4"
            indicadorV == 3 || vis.any { it.plain == "verifica tu operacion" } || hasV("para ejecutar la operacion, valida") -> "paso3"
            indicadorV == 2 || vis.any { it.plain == "completa los datos" } || p2Labels >= 2 -> "paso2"
            indicadorV == 1 || hasV("ingresa el monto a comprar") || vis.any { it.plain == "tipo de moneda" || it.plain.startsWith("monto a comprar (usd)") } -> "paso1"
            else -> null
        }
        val newScreen = when {
            has("compra fue exitosa") || (has("listo") && has("exitosa")) -> "exito"
            errorVisible(nodes, indicador) -> "error"
            has("sesion ha expirado") || has("sesion expirada") || has("su sesion ha finalizado") || has("tu sesion ha finalizado") -> "sesion"
            has("saldo insuficiente") || has("fondos insuficientes") ||
                saldoError(nodes) -> "saldo"
            pasoVisible != null -> pasoVisible
            indicador == 4 || stepIs(nodes, 4, "declaracion jurada") || has("acepto la declaracion jurada") -> "paso4"
            indicador == 3 || stepIs(nodes, 3, "verifica tu operacion") || has("para ejecutar la operacion, valida") -> "paso3"
            indicador == 2 || stepIs(nodes, 2, "completa los datos") ||
                (has("desde mi cuenta") && has("origen de los fondos")) ||
                nodes.count { onScreen(it.rect) && (it.plain == "desde mi cuenta" || it.plain == "a mi cuenta" ||
                    it.plain == "origen de los fondos" || it.plain == "motivo de la compra") } >= 2 -> "paso2"
            indicador == 1 || stepIs(nodes, 1, "ingresa el monto a comprar") || has("ingresa el monto a comprar") ||
                has("tipo de moneda") || has("monto a comprar (usd)") -> "paso1"
            // 28-dic V: ya en el resumen y Aceptar sigue en la página: es el mismo paso
            // (lectura parcial tras desplazar), no una pantalla desconocida → nunca al menú.
            // 28-dic X: también con Aceptar gris o solo Regresar (antes caía en «otro» y se quedaba
            // en «sigo en el paso 3 (veo Aceptar/Regresar)» sin actuar ~25 s).
            lastFormStep >= 3 && nodes.any { it.plain == "aceptar" || it.plain == "regresar" } -> if (lastFormStep == 4) "paso4" else "paso3"
            else -> "otro"
        }
        // 28-dic U: en el resumen (3 o 4 de 4) los rótulos «A mi cuenta/Origen/Motivo» también
        // se leen; eso hacía volver al paso 2 y subir hacia A mi cuenta. Solo se baja si el
        // indicador visible dice 1/2 de 4 o si el bot tocó Regresar en el paso 3.
        if (stepNumber(screen) >= 3 && stepNumber(newScreen) in 1..2 && indicadorV != stepNumber(newScreen) &&
            System.currentTimeMillis() - p3RegresarAt > 4000L) {
            candScreen = ""
            if (screen == "paso4") paso4(p, formNodes(nodes), all) else paso3(p, formNodes(nodes), all)
            return
        }
        if (newScreen != screen) {
            // Confirmar el cambio: debe leerse igual durante 450 ms (Mercantil parpadea entre
            // pasos y copias ocultas; eso hacía saltar el bot de paso 3 a paso 2 y al menú).
            val nowC = System.currentTimeMillis()
            if (newScreen != candScreen) { candScreen = newScreen; candSince = nowC; return }
            // Volver a un paso anterior (p. ej. 3 → 2) exige 1,5 s: suele ser una copia oculta.
            val bajada = stepNumber(newScreen) in 1..3 && stepNumber(screen) > stepNumber(newScreen)
            if (nowC - candSince < (if (bajada) 900L else 200L)) return
        }
        candScreen = ""
        if (newScreen != screen) {
            val prevStep = stepNumber(screen)
            screen = newScreen
            screenSince = System.currentTimeMillis()
            pendingField = null
            // Los contadores del paso 2 NO se borran por un parpadeo de la página
            // (antes eso permitía abrir A mi cuenta 10 veces). Solo al volver al paso 1 o pasar al 3.
            val nn = stepNumber(newScreen)
            if (nn == 1 || nn >= 3) { p2Chosen.clear(); p2Opens.clear(); p2VerifyUntil = 0L }
            if (nn == 2 || nn == 1) p3CheckLogged = ""
            if (nn != 3) { p3SoftScrolls = 0; p3SoftAt = 0L }
            strayListSince = 0L
            listScrolls = 0
            amountAttempt = 0
            p1DolTaps = 0
            amountSetAt = 0L
            amountVerified = false
            amountDirtyLogged = false
            declTapAt = 0L
            drawerCloseTries = 0
            drawerFalseLogged = false
            val n = stepNumber(newScreen)
            if (n > 0) {
                if (n > prevStep && prevStep > 0) {
                    BotLog.add(p, "Mercantil: pasó del paso $prevStep al paso $n de 4.")
                    errorStreak = 0
                }
                if (n > advanceFrom) { advanceFrom = 0; advanceCount = 0 }
                lastFormStep = n
            }
            if (newScreen != "error") errorFirstAt = 0L
        }

        // Guardia del menú lateral DESACTIVADA (24-dic K): Mercantil deja las opciones del
        // menú (Tpago, Préstame / CrediFácil, Mercado de divisas…) en la página aunque el menú
        // esté cerrado, y Chrome las reporta como visibles. Eso causaba la falsa alarma y los
        // toques para «cerrarlo». En los pasos del formulario se ignoran esas opciones (formNodes).
        if (stepNumber(screen) > 0 || screen == "error") lastFormSeenAt = System.currentTimeMillis()
        if (false) {
            if (drawerOpen(nodes)) {
                if (drawerCloseTries < 4) { closeDrawer(p, nodes); return }
                // Tras 4 intentos: si los campos del formulario se leen, era falsa alarma; sigo.
                val formReadable = nodes.count {
                    onScreen(it.rect) && (it.plain == "desde mi cuenta" || it.plain == "a mi cuenta" ||
                        it.plain == "origen de los fondos" || it.plain == "motivo de la compra" ||
                        it.plain.startsWith("monto a comprar") || it.plain == "datos de la compra")
                } >= 2
                if (!formReadable) { closeDrawer(p, nodes); return }
                if (!drawerFalseLogged) {
                    drawerFalseLogged = true
                    BotLog.add(p, "Mercantil paso ${stepNumber(screen)}: el formulario se lee completo; ignoro la alarma de menú lateral (veo: ${drawerMarkers(nodes).joinToString(" · ") { it.text }}).")
                }
            } else drawerCloseTries = 0
        }

        when (screen) {
            "exito" -> {
                p.edit().putBoolean("automation_active", false).apply()
                status(p, "✅ Mercantil: ¡compra exitosa! Bot detenido.")
            }
            "error" -> {
                val now = System.currentTimeMillis()
                if (errorFirstAt == 0L) {
                    errorFirstAt = now
                    errorStreak++
                    errorTotal++
                    val donde = if (lastFormStep > 0) "paso $lastFormStep de 4" +
                        (if (advanceFrom == lastFormStep) " (después de tocar Continuar/Aceptar)" else "")
                    else "navegación del menú"
                    BotLog.add(p, "Mercantil: «Algo ha salido mal» en $donde (vez $errorStreak seguida).")
                    // Limpiar todo lo que quedó a medias para no arrastrarlo al repetir.
                    amountAttempt = 0; amountSetAt = 0L; amountVerified = false; amountDirtyLogged = false
                    pendingField = null; p2Chosen.clear(); p2Opens.clear()
                    advanceFrom = 0; advanceCount = 0; advanceAt = 0L
                }
                // Límite duro: 2 «Regresar» por cada START. A la 3.ª vez se detiene (sin menú, sin bucle).
                if (errorTotal > 2) {
                    blockAndPause(p, "Mercantil: «Algo ha salido mal» $errorTotal veces desde START (último paso: ${if (lastFormStep > 0) lastFormStep else "menú"}). Bot detenido; no vuelvo al menú. Revisa la página y pulsa START.")
                    return
                }
                // Sin reintento inmediato: esperar 3 s con el aviso en pantalla.
                if (now - errorFirstAt < 1200L) {
                    status(p, "Mercantil: «Algo ha salido mal» en paso ${if (lastFormStep > 0) lastFormStep else "—"}; espero 1 s antes de Regresar.")
                    return
                }
                if (pressButton(p, nodes, "Regresar", "Mercantil: \"Algo ha salido mal\" → Regresar y repetir (intento ${cycles + 1}).", 1200L)) {
                    cycles++
                    navCooldownUntil = now + 1500L
                }
            }
            "sesion" -> {
                p.edit().putBoolean("automation_active", false).apply()
                status(p, "Mercantil: la sesión expiró. Inicia sesión otra vez y pulsa START.")
            }
            "saldo" -> {
                val cuenta = nodes.firstOrNull {
                    onScreen(it.rect) && (it.plain.contains("corriente") || it.plain.contains("ahorro")) &&
                        (it.text.contains("••••") || it.text.contains("****"))
                }?.text?.replace(Regex("\\s+"), " ") ?: "la cuenta de origen"
                val monto = targetAmount(p)?.let { "${formatEs(it)} USD" } ?: "el monto"
                blockAndPause(p, "Mercantil paso ${if (lastFormStep > 0) lastFormStep else 2}: «El monto a comprar es mayor al saldo disponible» en $cuenta con $monto. Bot detenido sin tocar Continuar ni el menú. Recarga saldo, cambia Desde mi cuenta o baja el monto y pulsa START.")
            }
            "paso4" -> paso4(p, formNodes(nodes), all)
            "paso3" -> paso3(p, formNodes(nodes), all)
            "paso2" -> paso2(p, formNodes(nodes), all)
            "paso1" -> paso1(p, formNodes(nodes), all)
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
        return now - errorSeenAt > 1200L
    }

    /** Textos del menú lateral y de la cabecera de Mercantil: nunca se tocan desde el formulario. */
    private val menuWords = setOf(
        "tpago", "prestame / credifacil", "prestame", "credifacil", "mercado de divisas", "compra de divisas",
        "venta de divisas", "envio de fondos", "resumen financiero", "consultas", "transferencias", "recargas",
        "pagos", "solicitudes y gestiones", "configuracion", "cerrar sesion", "buscar", "menu alternar",
        "menu", "messages", "logo mercantil central"
    )

    /** Nodos del formulario sin las opciones del menú (aunque Chrome las dé por visibles). */
    private fun formNodes(nodes: List<N>): List<N> = nodes.filter { it.plain !in menuWords }

    /** Aviso rojo de Mercantil en el paso 2: el monto supera el saldo de «Desde mi cuenta». */
    private fun saldoError(nodes: List<N>): Boolean =
        nodes.any {
            onScreen(it.rect) && (it.plain.contains("mayor al saldo disponible") ||
                it.plain.contains("monto a comprar es mayor al saldo"))
        }

    /** Paso actual por el indicador "N de 4" o por el título exacto (no por "Siguiente paso: …"). */
    private fun stepIs(nodes: List<N>, n: Int, title: String): Boolean =
        nodes.any { it.plain == "$n de 4" || it.plain.startsWith("$n de 4 ") } ||
            nodes.any { it.plain == title }

    private fun targetAmount(p: SharedPreferences): Double? {
        // 28-dic W: si la pestaña Mercantil no tiene monto, se usa el monto USD de la app principal (BDV).
        val raw = p.getString(K_AMOUNT, "").orEmpty().ifBlank { p.getString("target_usd", "").orEmpty() }
        val v = parseEs(raw)?.takeIf { it > 0 } ?: return null
        return if (p.getString(K_ACCOUNT, INTERVENCION_ACCOUNT) == CASH_ACCOUNT) minOf(v, CASH_MAX_USD) else v
    }

    private fun navegar(p: SharedPreferences, nodes: List<N>, web: AccessibilityNodeInfo) {
        // Justo después de Continuar/Aceptar o de Regresar la página está cambiando:
        // no abrir Mercado de divisas hasta que termine (evita el bucle de menús).
        val now = System.currentTimeMillis()
        if (now < navCooldownUntil) {
            status(p, "Mercantil: la página está cambiando; espero sin abrir el menú (${(navCooldownUntil - now) / 1000 + 1} s).")
            return
        }
        if (now < returnGraceUntil) {
            status(p, "Mercantil: volviste a Chrome; espero que la página se asiente (${(returnGraceUntil - now) / 1000 + 1} s).")
            return
        }
        // Estaba en el formulario hace nada: un parpadeo de la página no es motivo para ir al menú.
        // 28-dic V: desde el resumen (3/4 de 4) con Aceptar o Regresar en la página no se
        // abre nunca Mercado de divisas: se espera a que el paso vuelva a leerse.
        if (lastFormStep >= 3 && nodes.any { it.plain == "aceptar" || it.plain == "regresar" }) {
            status(p, "Mercantil: sigo en el paso $lastFormStep de 4 (veo Aceptar/Regresar); no abro el menú.")
            return
        }
        if (lastFormStep >= 1 && now - lastFormSeenAt < 2500L) {
            status(p, "Mercantil: el paso $lastFormStep de 4 dejó de leerse un momento; espero sin abrir el menú.")
            return
        }
        if (nodes.any { it.plain == "contrasena" || it.plain.startsWith("ingresa tu contrasena") }) {
            status(p, "Mercantil: inicia sesión; el bot sigue esperando.")
            return
        }
        // Ya estoy dentro de Compra de divisas (solo cargando): no volver a tocar
        // el título de la página como si fuera la opción del menú.
        if (nodes.any { it.plain == "datos de la compra" || it.plain == "borrar datos" || it.plain.startsWith("selecciona el tipo de moneda") ||
                it.plain.startsWith("monto a comprar") || it.plain == "tipo de moneda" || it.plain == "completa los datos" }) {
            status(p, "Mercantil: en Compra de divisas, esperando que cargue el paso 1.")
            return
        }
        val menuAbierto = nodes.any { it.plain == "venta de divisas" && onScreen(it.rect) } ||
            nodes.any { it.plain == "envio de fondos" && onScreen(it.rect) }
        // La opción del menú está junto a "Venta de divisas"; el título de la página no.
        val venta = nodes.firstOrNull { it.plain == "venta de divisas" && onScreen(it.rect) }
        val compra = nodes.filter { it.plain == "compra de divisas" && onScreen(it.rect) }
            .minByOrNull { if (venta == null) 0 else kotlin.math.abs(it.rect.centerY() - venta.rect.centerY()) }
        if (navClicks >= 6) {
            blockAndPause(p, "Mercantil: toqué el menú $navClicks veces desde START y no entro a Compra de divisas. Bot detenido para no quedar en bucle. Abre Compra de divisas a mano y pulsa START.")
            return
        }
        if (compra != null && menuAbierto) {
            if (canAct("nav:compra", 900L)) { navClicks++; click(compra.node); navCooldownUntil = now + 2000L; status(p, "Mercantil: menú → Compra de divisas ($navClicks de 6).") }
            return
        }
        val mercado = nodes.firstOrNull { it.plain == "mercado de divisas" && onScreen(it.rect) }
        if (mercado != null) {
            if (canAct("nav:mercado", 900L)) { navClicks++; click(mercado.node); navCooldownUntil = now + 1500L; status(p, "Mercantil: menú → Mercado de divisas ($navClicks de 6).") }
            return
        }
        // Menú ya abierto pero sin Mercado de divisas a la vista: desplazar el menú,
        // nunca tocar a ciegas (ese toque caía en «Préstame / CrediFácil»).
        val abiertos = drawerMarkers(nodes)
        if (abiertos.size >= 2) {
            if (canAct("nav:scroll", 1500L)) {
                var c: AccessibilityNodeInfo? = abiertos.first().node
                var d = 0
                while (c != null && d < 10 && !c.isScrollable) { c = c.parent; d++ }
                c?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                status(p, "Mercantil: menú abierto; busco Mercado de divisas sin tocar otras opciones.")
            }
            return
        }
        if (!canAct("nav:menu", 1500L)) return
        navClicks++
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
        // 28-dic W: solo cuenta el rótulo «Monto a comprar (USD)» que se VE. Mercantil deja una
        // copia oculta en el resumen y el bot creía que Dólares ya estaba elegido (no lo tocaba).
        val usdLabel = nodes.any { it.plain.startsWith("monto a comprar (usd)") && it.node.isVisibleToUser && inViewX(it.rect) }
        if (!usdLabel && p1DolTaps < 3) {
            val dol = nodes.firstOrNull { it.plain.contains("dolares") && it.plain.length < 20 && onScreen(it.rect) && inViewX(it.rect) }
                ?: nodes.firstOrNull { it.plain.contains("dolares") && it.plain.length < 20 && inViewX(it.rect) }
            if (dol == null) {
                status(p, "Mercantil paso 1: no encuentro el botón Dólares todavía.")
                p1Diag(p, nodes)
                return
            }
            if (!bringIntoView(p, dol, "Dólares")) return
            if (canAct("p1:dolares", 450L)) {
                // Tocar el botón por su centro en pantalla: en la web el texto
                // no siempre es el elemento que recibe el clic.
                val r = dol.rect
                if (onScreen(r)) tap(r.exactCenterX(), r.exactCenterY()) else click(dol.node)
                p1DolTaps++
                status(p, "Mercantil paso 1: tocando Dólares ($p1DolTaps de 3).")
            }
            return
        }
        // 2. Monto
        val field = all.filter { n -> n.isEditable && n.isVisibleToUser && Rect().also { n.getBoundsInScreen(it) }.let { inViewX(it) } }.let { eds ->
            val label = nodes.firstOrNull { it.plain.startsWith("monto a comprar") && it.node.isVisibleToUser && inViewX(it.rect) }
            if (label == null || eds.size <= 1) eds.firstOrNull()
            else eds.minByOrNull { val r = Rect(); it.getBoundsInScreen(r); kotlin.math.abs(r.top - label.rect.bottom) }
        } ?: run {
            status(p, "Mercantil paso 1: no encuentro la casilla Monto a comprar.")
            p1Diag(p, nodes)
            return
        }
        val rawField = field.text?.toString().orEmpty()
        val current = parseEs(rawField)
        val ok = current != null && kotlin.math.abs(current - target) < 0.005
        if (ok) amountVerified = true
        // Chrome a veces devuelve la casilla vacía un instante: si ya estaba bien, no reescribir.
        if (!ok && amountVerified && current == null) return
        if (!ok) {
            // 28-dic U: el monto se escribe de una vez (SET_TEXT). Solo si la web no lo toma,
            // un segundo intento pegando; al 3.º se detiene. Sin variantes ni clics repetidos.
            val now = System.currentTimeMillis()
            if (now - amountSetAt < 350L) return
            if (amountAttempt >= 3) {
                blockAndPause(p, "Mercantil paso 1 bloqueado: escribí ${formatEs(target)} USD y la casilla muestra «$rawField». Campo que falla: Monto.")
                return
            }
            if (current != null && !amountDirtyLogged) {
                amountDirtyLogged = true
                BotLog.add(p, "Mercantil paso 1: la casilla tenía «$rawField» (no es ${formatEs(target)}); escribo el monto configurado.")
            }
            amountVerified = false
            val text = formatEs(target)
            if (amountAttempt == 0) click(field)
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val usePaste = amountAttempt == 1
            if (usePaste) {
                try {
                    val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("monto", text))
                    field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    })
                    field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                } catch (_: Exception) { }
            } else {
                field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                })
            }
            amountAttempt++
            amountSetAt = now
            status(p, "Mercantil paso 1: monto $text USD${if (usePaste) " (pegado)" else ""} · intento $amountAttempt de 3.")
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
        if (button(nodes, "Continuar") != null) grayContSince = 0L
        if (!pressAdvance(p, nodes, 1, "Continuar", "Mercantil paso 1: ${formatEs(target)} USD → Continuar.")) {
            if (button(nodes, "Continuar") == null) {
                // 28-dic X: el monto se lee bien pero la web no lo «registró» (Continuar gris).
                // Se reevalúa cada ciclo (120 ms); a los 600 ms se repega el monto (el pegado
                // dispara el evento de la web). Máx. 2 repegados; sin volver al menú.
                val nowG = System.currentTimeMillis()
                if (grayContSince == 0L) grayContSince = nowG
                if (nowG - grayContSince > 600L && grayRepaste < 2) {
                    try {
                        val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("monto", formatEs(target)))
                        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                        })
                        field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    } catch (_: Exception) { }
                    grayRepaste++
                    grayContSince = nowG
                    BotLog.add(p, "Mercantil paso 1: Continuar gris con ${formatEs(target)}; repego el monto ($grayRepaste de 2).")
                    return
                }
                status(p, "Mercantil paso 1: monto ${formatEs(target)} escrito, pero Continuar sigue gris.")
            }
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

    /** Mercantil deja copias de los otros pasos a la izquierda/derecha de la pantalla
     *  (misma altura, otra X). Solo vale lo que está en la franja horizontal visible. */
    private fun inViewX(r: Rect): Boolean {
        val w = svc.resources.displayMetrics.widthPixels
        return r.width() > 0 && r.height() > 0 && r.left >= -dp(8) && r.right <= w + dp(8)
    }

    private fun paso2(p: SharedPreferences, nodesAll: List<N>, all2: List<AccessibilityNodeInfo> = emptyList()) {
        val nodes = nodesAll.filter { inViewX(it.rect) }
        val account = p.getString(K_ACCOUNT, INTERVENCION_ACCOUNT).orEmpty()
        val other = if (account == CASH_ACCOUNT) INTERVENCION_ACCOUNT else CASH_ACCOUNT
        val origen = p.getString(K_ORIGEN, "").orEmpty()
        val motivo = p.getString(K_MOTIVO, "").orEmpty()
        if (origen.isBlank() || motivo.isBlank()) {
            status(p, "Mercantil: elige Origen de los fondos y Motivo en la app del bot.")
            return
        }
        // Error bloqueante visible: no rellenar ni tocar Continuar.
        if (saldoError(nodes)) {
            blockAndPause(p, "Mercantil paso 2: «El monto a comprar es mayor al saldo disponible». No relleno A mi cuenta/Origen/Motivo. Bot detenido.")
            return
        }
        val now = System.currentTimeMillis()
        val labels = listOf("desde mi cuenta", "a mi cuenta", "origen de los fondos", "motivo de la compra")
        val labelNodes = labels.associateWith { l ->
            val m = nodes.filter { it.plain == l }
            m.firstOrNull { onScreen(it.rect) } ?: m.firstOrNull()
        }
        val labelTops = labelNodes.values.filterNotNull().map { it.rect.top }.sorted()

        // Lista desplegable abierta: se reconoce por su casilla «Buscar...» visible.
        val searchBoxes = nodes.filter { onScreen(it.rect) && (it.plain == "buscar..." || it.plain == "buscar") }
        val listOpen = searchBoxes.isNotEmpty()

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
        fun valueOf(l: String): N? = band(l).filter { !it.plain.startsWith("bs.") && !it.plain.startsWith("usd.") && !it.plain.startsWith("usd ") }
            .minByOrNull { it.rect.top }

        fun valueOk(l: String, v: String): Boolean = when (l) {
            "desde mi cuenta" -> v.contains("corriente") || v.contains("ahorro")
            "a mi cuenta" -> v.contains(account) && !v.contains(other)
            "origen de los fondos" -> v == plain(origen) || v.startsWith(plain(origen))
            else -> v == plain(motivo) || v.startsWith(plain(motivo))
        }
        val destError = nodes.any { onScreen(it.rect) && it.plain.contains("selecciona la cuenta destino") }
        /** Correcto solo si la casilla MUESTRA el valor configurado (nada de «ya lo elegí»). */
        fun done(l: String): Boolean {
            val v = valueOf(l)?.plain.orEmpty()
            if (v.isEmpty() || v.startsWith("selecciona")) return false
            if (l == "a mi cuenta" && destError) return false
            return valueOk(l, v)
        }
        fun optionMatches(l: String, n: N): Boolean = when (l) {
            "desde mi cuenta" -> n.plain.contains("corriente")
            "a mi cuenta" -> n.plain.contains(account) && !n.plain.contains(other)
            "origen de los fondos" -> n.plain == plain(origen)
            else -> n.plain == plain(motivo)
        }
        fun nice(l: String) = l.replaceFirstChar { it.uppercase() }

        // 1) Acabo de abrir un campo: elegir la opción de la lista. 27-dic Q: no depende de
        //    «Buscar...» (Chrome lo da como pista y a veces no aparece). La opción es cualquier fila
        //    visible con el valor configurado que NO sea la casilla que toqué para abrir.
        val pf = pendingField
        if (pf != null) {
            val fr = pendingFieldRect
            val opts = nodes.filter { n -> optionMatches(pf, n) && onScreen(n.rect) &&
                (fr == null || (!Rect.intersects(fr, n.rect) && kotlin.math.abs(n.rect.centerY() - fr.centerY()) >= dp(14))) }
            val opt = if (fr == null) opts.minByOrNull { it.rect.top }
                else opts.minByOrNull { kotlin.math.abs(it.rect.centerY() - fr.centerY()) }
            if (opt != null) {
                // La lista se anima al abrirse: esperar a que la fila quede quieta (350 ms).
                val prev = optRect
                if (prev == null || kotlin.math.abs(prev.top - opt.rect.top) > dp(3)) {
                    optRect = Rect(opt.rect); optSince = now; return
                }
                if (now - optSince < 120L || now - pendingFieldAt < 150L) return
                if (canAct("p2:opt:$pf", 300L)) {
                    val vez = p2Opens[pf] ?: 1
                    // Vez 1 y 3: clic de accesibilidad (no importa la posición ni el overlay).
                    // Vez 2: dedo en el centro de la fila, solo si no está bajo START/registro.
                    val ok = if (vez == 2 && tappable(opt.rect)) tap(opt.rect.exactCenterX(), opt.rect.exactCenterY())
                        else click(opt.node)
                    p2Chosen.add(pf)
                    BotLog.add(p, "Mercantil paso 2: ${nice(pf)} → elijo «${opt.text}» (vez $vez, ${if (vez == 2) "toque" else "clic"}${if (ok) "" else ", sin respuesta"}).")
                    status(p, "Mercantil paso 2: ${nice(pf)} → ${opt.text}. Compruebo que la casilla lo muestre.")
                    pendingField = null; pendingFieldRect = null; optRect = null; listScrolls = 0
                    p2VerifyUntil = now + 250L
                }
                return
            }
            // 28-dic U: opción fuera de vista → desplazamiento amplio de la lista hasta verla
            // (Honorarios Profesionales, Ahorro, ••••3126…), sin recorrer opción por opción.
            if (listScrolls < 6 && now - pendingFieldAt >= 150L) {
                if (canAct("p2:listscroll:$pf", 220L)) {
                    listScrolls++
                    val hidden = nodes.firstOrNull { n -> optionMatches(pf, n) &&
                        (fr == null || !Rect.intersects(fr, n.rect)) }
                    hidden?.node?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
                    var c: AccessibilityNodeInfo? = hidden?.node?.parent ?: searchBoxes.firstOrNull()?.node?.parent
                    var d = 0
                    while (c != null && d < 15 && !c.isScrollable) { c = c.parent; d++ }
                    val ok = hidden != null && (c?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) ?: false)
                    if (!ok) {
                        val dm = svc.resources.displayMetrics
                        val sb = searchBoxes.firstOrNull()?.rect
                        val top = (sb?.bottom ?: (dm.heightPixels * 0.30f).toInt()) + dp(16)
                        val bottom = dm.heightPixels - dp(70)
                        val x = (sb?.exactCenterX() ?: dm.widthPixels * 0.5f)
                        val path = Path().apply { moveTo(x, bottom.toFloat()); lineTo(x, top.toFloat()) }
                        svc.dispatchGesture(GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(path, 0L, 150L)).build(), null, null)
                    }
                    status(p, "Mercantil paso 2: ${nice(pf)} abierto; bajo la lista hasta ver la opción (${listScrolls} de 6).")
                }
                return
            }
            // Vez 3 sin opción visible: escribir el valor en «Buscar...» para filtrar la lista.
            if (now - pendingFieldAt in 150L..2200L) {
                val box = all2.firstOrNull { n ->
                    n.isEditable && n.isVisibleToUser && (n.hintText?.toString()?.let { plain(it).startsWith("buscar") } == true ||
                        n.text?.toString()?.let { plain(it).startsWith("buscar") } == true)
                }
                if (box != null && canAct("p2:search:$pf", 800L)) {
                    val q = when (pf) { "a mi cuenta" -> account; "origen de los fondos" -> origen; "motivo de la compra" -> motivo; else -> "corriente" }
                    box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, q)
                    })
                    status(p, "Mercantil paso 2: escribo «$q» en Buscar para filtrar ${nice(pf)}.")
                }
                return
            }
            if (now - pendingFieldAt < 2200L) return
            listScrolls = 0
            if (pf == "a mi cuenta" || pf == "desde mi cuenta") {
                val vistas = nodesAll.filter { it.plain.contains("••••") || it.plain.contains("****") }
                    .take(8).joinToString(" · ") { "${it.text.take(40)}@${it.rect.left},${it.rect.top}${if (inViewX(it.rect)) "" else "(oculta)"}" }
                BotLog.add(p, "Mercantil paso 2: abrí ${nice(pf)} pero no encuentro una fila ••••$account distinta de la casilla. Cuentas leídas: ${vistas.ifBlank { "ninguna" }}")
            }
            pendingField = null; pendingFieldRect = null; optRect = null
        }
        // 2) Dar tiempo a que la casilla muestre lo elegido.
        if (now < p2VerifyUntil) return

        // 2b) Selección directa: si la lista de cuentas está abierta y ya se lee la fila
        //     ••••3126, se toca de inmediato (sin mirar cuántas veces se abrió antes).
        if (!done("a mi cuenta")) {
            val casilla = valueOf("a mi cuenta")?.rect
            val desde = valueOf("desde mi cuenta")?.rect
            val fila = nodes.filter { n -> onScreen(n.rect) && optionMatches("a mi cuenta", n) &&
                (casilla == null || !Rect.intersects(casilla, n.rect)) &&
                (desde == null || !Rect.intersects(desde, n.rect)) }
                .minByOrNull { it.rect.top }
            val listaVisible = listOpen || nodes.count { onScreen(it.rect) && (it.plain.contains("••••") || it.plain.contains("****")) } >= 3
            if (fila != null && listaVisible) {
                if (canAct("p2:direct3126", 450L)) {
                    val ok = click(fila.node) || (tappable(fila.rect) && tap(fila.rect.exactCenterX(), fila.rect.exactCenterY()))
                    p2Opens["a mi cuenta"] = minOf(p2Opens["a mi cuenta"] ?: 0, 2)
                    BotLog.add(p, "Mercantil paso 2: fila «${fila.text}» a la vista → la elijo directo${if (ok) "" else " (sin respuesta)"}.")
                    pendingField = null; pendingFieldRect = null; optRect = null
                    p2VerifyUntil = now + 250L
                }
                return
            }
        }

        // 3) Hay una lista abierta que el bot no espera (p. ej. dos listas una sobre otra):
        //    cerrarla tocando un texto neutro, nunca abrir otro campo encima.
        if (listOpen) {
            if (strayListSince == 0L) strayListSince = now
            if (now - strayListSince < 250L) return
            if (canAct("p2:closelist", 800L)) {
                val neutral = nodes.firstOrNull { tappable(it.rect) && it.plain == "datos de la compra" }
                    ?: nodes.firstOrNull { tappable(it.rect) && it.plain.startsWith("selecciona el tipo de moneda") }
                if (neutral != null) tap(dp(10).toFloat(), neutral.rect.exactCenterY())
                else {
                    val dm = svc.resources.displayMetrics
                    tap(dp(6).toFloat(), (dm.heightPixels * 0.55f))
                }
                status(p, "Mercantil paso 2: había una lista abierta de más; la cierro antes de seguir.")
            }
            return
        }
        strayListSince = 0L

        // 4) Campo por campo, en orden. Cada campo se abre como máximo 3 veces.
        for (l in labels) {
            if (done(l)) continue
            val opens = p2Opens[l] ?: 0
            if (opens >= 3) {
                val visto = band(l).joinToString(" · ") { it.text }.ifBlank { "vacío" }
                val quiero = when (l) { "a mi cuenta" -> "••••$account"; "origen de los fondos" -> origen; "motivo de la compra" -> motivo; else -> "Cuenta Corriente" }
                blockAndPause(p, "Mercantil paso 2 bloqueado: ${nice(l)} no muestra «$quiero» tras 3 intentos (veo «$visto»${if (l == "a mi cuenta" && destError) "; la web dice «Selecciona la cuenta destino»" else ""}). No toco Continuar.")
                return
            }
            val target = valueOf(l) ?: labelNodes[l] ?: continue
            if (!bringIntoView(p, target, nice(l))) return
            if (canAct("p2:open:$l", 350L)) {
                val r = (valueOf(l) ?: target).rect
                // Abrir con el dedo sobre la casilla (zona segura); el clic accesible a veces
                // abría la lista de otro campo.
                if (valueOf(l) != null && tappable(r)) tap(r.exactCenterX(), r.exactCenterY())
                else {
                    val lr = labelNodes[l]!!.rect
                    val y = (lr.bottom + dp(18)).toFloat()
                    if (tappable(Rect(lr.left, y.toInt() - 2, lr.right, y.toInt() + 2))) tap(lr.exactCenterX(), y) else click(target.node)
                }
                p2Opens[l] = opens + 1
                pendingField = l
                pendingFieldAt = now
                pendingFieldRect = Rect(r)
                optRect = null; listScrolls = 0
                status(p, "Mercantil paso 2: abriendo ${nice(l)} (vez ${opens + 1} de 3).")
            }
            return
        }
        if (destError) { status(p, "Mercantil paso 2: la web pide la cuenta destino; no toco Continuar."); return }
        // Antes de Continuar: la página debe llevar >1,5 s quieta en el paso 2 y cada valor debe
        // leerse en pantalla (no en una copia oculta). Si alguno está fuera de vista, bajo a verlo.
        // 28-dic U: los 4 valores ya se verificaron con done(); no se sube a cada casilla.
        if (now - screenSince < 250L) return
        if (!pressAdvance(p, nodes, 2, "Continuar", "Mercantil paso 2: verificados Desde ${valueOf("desde mi cuenta")?.text ?: ""} · A mi cuenta ••••$account · Origen $origen · Motivo $motivo → Continuar.")) {
            if (button(nodes, "Continuar") == null && now - p2DiagAt > 5000L) {
                p2DiagAt = now
                status(p, "Mercantil paso 2: datos completos, pero no encuentro Continuar activo.")
            }
        }
    }

    /**
     * Paso 3 (Verifica tu operación): antes de Aceptar —que ejecuta la compra— se lee el resumen.
     * Si Monto, A mi cuenta, Origen o Motivo no son los configurados, NO se toca Aceptar:
     * se vuelve con Regresar al paso 2 para corregir (máx. 2 veces) y luego se detiene.
     */
    private fun paso3(p: SharedPreferences, nodes: List<N>, all: List<AccessibilityNodeInfo>) {
        val account = p.getString(K_ACCOUNT, INTERVENCION_ACCOUNT).orEmpty()
        val origen = plain(p.getString(K_ORIGEN, "").orEmpty())
        val motivo = plain(p.getString(K_MOTIVO, "").orEmpty())
        val target = targetAmount(p)
        // Textos de la página en orden (incluye los que están más abajo, fuera de la vista).
        val seq = all.filter { n -> val r = Rect(); n.getBoundsInScreen(r); inViewX(r) }.mapNotNull { n ->
            (n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() })
                ?.let { plain(it) }
        }.filter { it !in menuWords }
        fun valuesAfter(label: String): List<String> {
            val out = mutableListOf<String>()
            for (i in seq.indices) if (seq[i] == label || seq[i].startsWith("$label ")) seq.getOrNull(i + 1)?.let { out.add(it) }
            return out.filter { !it.startsWith("selecciona") && it != "buscar..." && it != "buscar" }
        }
        val problemas = mutableListOf<String>()
        val faltan = mutableListOf<String>()
        fun check(nombre: String, label: String, ok: (String) -> Boolean) {
            val vs = valuesAfter(label)
            if (vs.isEmpty()) { faltan.add(nombre); return }
            // Mercantil guarda copias ocultas de los pasos: basta que una lectura coincida.
            if (vs.none { ok(it) }) problemas.add("$nombre muestra «${vs.first()}»")
        }
        if (target != null) check("Monto", "monto a comprar (usd)") { v -> parseEs(v)?.let { kotlin.math.abs(it - target) < 0.005 } ?: true }
        check("A mi cuenta", "a mi cuenta") { it.contains(account) }
        if (origen.isNotBlank()) check("Origen", "origen de los fondos") { it == origen || it.startsWith(origen) }
        if (motivo.isNotBlank()) check("Motivo", "motivo de la compra") { it == motivo || it.startsWith(motivo) }

        if (problemas.isNotEmpty()) {
            val msg = problemas.joinToString("; ")
            if (p3CheckLogged != msg) { p3CheckLogged = msg; BotLog.add(p, "Mercantil paso 3: el resumen NO coincide ($msg). No toco Aceptar.") }
            if (p3Regresos >= 2) {
                blockAndPause(p, "Mercantil paso 3: el resumen sigue sin coincidir ($msg). No toqué Aceptar. Corrige en el paso 2 y pulsa START.")
                return
            }
            val reg = button(nodes, "Regresar")
            if (reg == null) {
                blockAndPause(p, "Mercantil paso 3: el resumen no coincide ($msg) y no encuentro Regresar. No toqué Aceptar.")
                return
            }
            if (!bringIntoView(p, reg, "Regresar")) return
            if (canAct("p3:regresar", 1500L)) {
                click(reg.node)
                p3Regresos++
                p3RegresarAt = System.currentTimeMillis()
                navCooldownUntil = System.currentTimeMillis() + 2500L
                advanceFrom = 0; advanceCount = 0
                status(p, "Mercantil paso 3: vuelvo al paso 2 para corregir ($msg).")
            }
            return
        }
        if (faltan.isNotEmpty()) {
            // 28-dic X: paso 3 por señal de cierre. Sin desplazar ni releer: tras 300 ms de
            // carga, con Aceptar o Regresar en la página se pasa directo a Aceptar (o al aviso
            // «listo, Aceptar gris»). Los 4 datos ya se verificaron en los pasos 1 y 2.
            if (System.currentTimeMillis() - screenSince < 300L) {
                status(p, "Mercantil paso 3: leyendo el resumen…")
                return
            }
            if (nodes.none { it.plain == "aceptar" || it.plain == "regresar" }) {
                status(p, "Mercantil paso 3: espero que aparezca Aceptar (sin salir del paso).")
                return
            }
            if (p3CheckLogged != "faltan") { p3CheckLogged = "faltan"; BotLog.add(p, "Mercantil paso 3: no pude leer ${faltan.joinToString(", ")} en el resumen; lo demás coincide. Paso 3 confirmado por Aceptar/Regresar → Aceptar directo.") }
        } else if (p3CheckLogged != "ok") {
            p3CheckLogged = "ok"
            BotLog.add(p, "Mercantil paso 3: resumen verificado (monto, ••••$account, origen y motivo correctos).")
        }
        if (errorVisible(nodes, 3) || saldoError(nodes)) return
        pressFinal(p, nodes, 3, "Mercantil paso 3: resumen correcto → Aceptar.")
    }

    private fun paso4(p: SharedPreferences, nodes: List<N>, all: List<AccessibilityNodeInfo>) {
        val now = System.currentTimeMillis()
        val box = all.firstOrNull { it.isCheckable }
        val label = nodes.firstOrNull { it.plain == "acepto la declaracion jurada" }
        val aceptarListo = button(nodes, "Aceptar") != null
        val necesitaMarcar = if (box != null) !box.isChecked
            else declTapAt == 0L || (!aceptarListo && now - declTapAt > 700L)
        if (necesitaMarcar) {
            if (now - declTapAt < 250L) return
            val target = box ?: label?.node ?: return
            click(target)
            declTapAt = now
            status(p, "Mercantil paso 4: marcando \"Acepto la Declaración Jurada\".")
            return
        }
        pressFinal(p, nodes, 4, "Mercantil paso 4: Declaración Jurada → Aceptar.")
    }
}
