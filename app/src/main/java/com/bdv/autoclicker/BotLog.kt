package com.bdv.autoclicker

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro visible de estados y acciones del bot (últimas 300 líneas). */
object BotLog {
    const val KEY = "bot_log"
    private const val MAX = 300
    private val ignored = setOf(
        "Ventana BDV detectada; analizando controles visibles."
    )
    private var lastMsg = ""
    private var repeat = 0

    @Synchronized
    fun add(prefs: SharedPreferences, msg: String) {
        val clean = msg.replace("\n", " ").trim()
        if (clean.isEmpty() || clean in ignored) return
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val lines = lines(prefs).toMutableList()
        // Agrupar repeticiones aunque cambie un contador (ciclo 12 → 13,
        // "faltan 5 s" → "faltan 4 s"): se deja el texto más reciente con (xN).
        if (lines.isNotEmpty() && (clean == lastMsg || groupKey(clean) == groupKey(lastMsg))) {
            repeat++
            lastMsg = clean
            lines[lines.size - 1] = "$time  $clean  (x${repeat + 1})"
        } else {
            lastMsg = clean
            repeat = 0
            lines.add("$time  $clean")
        }
        while (lines.size > MAX) lines.removeAt(0)
        prefs.edit().putString(KEY, lines.joinToString("\n")).apply()
    }

    private fun groupKey(m: String): String = m.replace(Regex("""\d+([.,]\d+)?"""), "#")

    fun lines(prefs: SharedPreferences): List<String> =
        prefs.getString(KEY, "").orEmpty().split("\n").filter { it.isNotBlank() }

    @Synchronized
    fun clear(prefs: SharedPreferences) {
        lastMsg = ""
        repeat = 0
        prefs.edit().remove(KEY).apply()
    }
}
