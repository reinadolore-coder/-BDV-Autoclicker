package com.bdv.autoclicker

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.math.BigDecimal

/**
 * Observes visible BDV labels and reports the limit actually displayed.
 * It may click unique, exact "Divisas", "Compra", and non-final "Continuar"
 * controls only when their clickable ancestor is enabled. Disabled controls
 * are retried on subsequent accessibility events; no timed blind taps are used.
 * It fills only a uniquely labelled numeric "Monto" field. It never reads
 * editable-field contents, credentials, OTPs, PINs, or biometric data, and
 * never clicks "Comprar", biometric approval, or final transaction controls.
 */
class BdvAccessibilityService : AccessibilityService() {
    private var lastNotice = ""
    private var lastFilledFieldKey = ""
    private var lastActionKey = ""
    private var lastActionScreenSignature = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null ||
            (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
             event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) return

        val packageName = event.packageName?.toString() ?: return
        if (!packageName.contains("bdv", ignoreCase = true) &&
            !packageName.contains("venezuela", ignoreCase = true)) return

        val root = rootInActiveWindow ?: return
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
            for (i in 0 until node.childCount) collect(node.getChild(i))
        }

        collect(root)
        val joined = labels.joinToString(" ").lowercase()

        // Event-driven progression: prefer the menu's Compra option, then
        // a non-final Continuar button. Never tap Comprar or final approvals.
        // If the control is disabled, do not mark it as handled: a later
        // window-content event will retry after BDV enables it.
        val actionTarget = when {
            labels.any { it.trim().equals("Compra", ignoreCase = true) } -> "Compra"
            labels.any { it.trim().equals("Divisas", ignoreCase = true) } -> "Divisas"
            labels.any { it.trim().equals("Continuar", ignoreCase = true) } -> "Continuar"
            else -> null
        }
        if (actionTarget != null) {
            val actionKey = "$packageName:${root.windowId}:$actionTarget"
            val screenSignature = labels.joinToString("|").lowercase()
            if (actionKey != lastActionKey || screenSignature != lastActionScreenSignature) {
                val clicked = clickUniqueExactLabel(root, actionTarget)
                if (clicked) {
                    lastActionKey = actionKey
                    lastActionScreenSignature = screenSignature
                }
            }
        }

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

        val target = getSharedPreferences("bdv_state", MODE_PRIVATE)
            .getString("target_usd", null)?.trim()
        val visibleLimit = if (limitMatch != null) {
            getSharedPreferences("bdv_state", MODE_PRIVATE).getString("limit_usd", null)?.toDoubleOrNull()
        } else null
        val effectiveTarget = target?.toDoubleOrNull()?.let { requested ->
            if (visibleLimit != null && visibleLimit > 0) minOf(requested, visibleLimit) else requested
        }?.takeIf { it > 0 && it.isFinite() }?.let {
            BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
        }
        val amountLabelVisible = labels.any { it.trim().startsWith("monto", ignoreCase = true) }
        if (!amountLabelVisible) lastFilledFieldKey = ""

        if (!effectiveTarget.isNullOrBlank()) {
            val amountField = findUniquelyLabelledAmountField(root)
            if (amountField != null) {
                val inputClass = amountField.inputType and InputType.TYPE_MASK_CLASS
                val numericField = inputClass == InputType.TYPE_CLASS_NUMBER ||
                    inputClass == InputType.TYPE_CLASS_PHONE
                val fieldKey = "${packageName}:${amountField.windowId}:${amountField.viewIdResourceName ?: "monto"}:${effectiveTarget}"
                if (numericField && !amountField.isPassword && fieldKey != lastFilledFieldKey) {
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            effectiveTarget
                        )
                    }
                    if (amountField.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        lastFilledFieldKey = fieldKey
                        Toast.makeText(this, "Monto objetivo colocado. Revisa el valor antes de continuar.", Toast.LENGTH_LONG).show()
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
     * Clicks a single exact navigation label, if it resolves to one unique
     * clickable node (or clickable ancestor). Ambiguous matches are ignored.
     */
    private fun clickUniqueExactLabel(root: AccessibilityNodeInfo, target: String): Boolean {
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun find(node: AccessibilityNodeInfo?) {
            if (node == null) return
            val textLabel = node.text?.toString()?.trim().orEmpty()
            val descriptionLabel = node.contentDescription?.toString()?.trim().orEmpty()
            if (textLabel.equals(target, ignoreCase = true) ||
                descriptionLabel.equals(target, ignoreCase = true)) {
                matches.add(node)
            }
            for (i in 0 until node.childCount) find(node.getChild(i))
        }
        find(root)
        if (matches.size != 1) return false

        var candidate: AccessibilityNodeInfo? = matches.first()
        var depth = 0
        while (candidate != null && depth < 6) {
            if (candidate.isClickable && candidate.isEnabled) {
                return candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            candidate = candidate.parent
            depth++
        }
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
                val label = child.text?.toString()?.trim().orEmpty()
                    .ifBlank { child.contentDescription?.toString()?.trim().orEmpty() }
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

    override fun onInterrupt() { }
}
