package com.bdv.autoclicker

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast

/**
 * Observes visible UI labels only. It never reads password/OTP fields,
 * performs gestures, clicks bank controls, or confirms financial actions.
 */
class BdvAccessibilityService : AccessibilityService() {
    private var lastNotice = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return

        val packageName = event.packageName?.toString() ?: return
        if (!packageName.contains("bdv", ignoreCase = true) &&
            !packageName.contains("venezuela", ignoreCase = true)) return

        val root = rootInActiveWindow ?: return
        val labels = mutableListOf<String>()
        fun collect(node: android.view.accessibility.AccessibilityNodeInfo?) {
            if (node == null || labels.size >= 120) return
            val cls = node.className?.toString().orEmpty()
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            // Exclude editable fields to avoid collecting entered financial or secret data.
            if (!node.isEditable && !cls.contains("EditText", true)) {
                if (text.isNotBlank()) labels.add(text)
                if (desc.isNotBlank()) labels.add(desc)
            }
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }
        collect(root)
        val joined = labels.joinToString(" ").lowercase()
        val notice = when {
            "monto máximo" in joined && "300" in joined ->
                "BDV muestra un máximo de 300 USD. Revisa y ajusta el monto manualmente."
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