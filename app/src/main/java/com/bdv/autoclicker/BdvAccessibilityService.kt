package com.bdv.autoclicker

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * Observes visible BDV labels and reports the limit actually displayed.
 * It does not read editable fields, perform gestures, click bank controls,
 * or confirm financial actions.
 */
class BdvAccessibilityService : AccessibilityService() {
    private var lastNotice = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null ||
            (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
             event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) return

        val packageName = event.packageName?.toString() ?: return
        if (!packageName.contains("bdv", ignoreCase = true) &&
            !packageName.contains("venezuela", ignoreCase = true)) return

        val root = rootInActiveWindow ?: return
        val labels = mutableListOf<String>()

        fun collect(node: android.view.accessibility.AccessibilityNodeInfo?) {
            if (node == null || labels.size >= 160) return
            val cls = node.className?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            // Never inspect editable fields, where sensitive or entered values may appear.
            if (!node.isEditable && !cls.contains("EditText", true)) {
                if (text.isNotBlank()) labels.add(text)
                if (desc.isNotBlank()) labels.add(desc)
            }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }

        collect(root)
        val joined = labels.joinToString(" ").lowercase()
        val limitMatch = Regex("""monto\s+m[aá]ximo[^0-9]{0,100}([0-9][0-9.,]*)""")
            .find(joined)
        if (limitMatch != null) {
            val raw = limitMatch.groupValues[1]
            val normalizedAmount = when {
                raw.contains(',') && raw.contains('.') -> if (raw.lastIndexOf(',') > raw.lastIndexOf('.')) raw.replace(".", "").replace(',', '.') else raw.replace(",", "")
                raw.contains(',') -> raw.replace(',', '.')
                else -> raw
            }
            val numericLimit = normalizedAmount.toDoubleOrNull()
            if (numericLimit != null && numericLimit > 0) {
                getSharedPreferences("bdv_state", MODE_PRIVATE).edit()
                    .putString("limit_text", raw)
                    .putString("limit_usd", numericLimit.toString())
                    .apply()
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

    override fun onInterrupt() { }
}
