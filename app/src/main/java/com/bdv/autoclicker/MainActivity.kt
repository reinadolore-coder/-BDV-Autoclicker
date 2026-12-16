package com.bdv.autoclicker

import android.app.Activity
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var startButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 36, 28, 28)
            setBackgroundColor(0xFFF5F7FA.toInt())
        }

        val title = TextView(this).apply {
            text = "BDV AUTCLICKER"
            textSize = 25f
            setTypeface(null, Typeface.BOLD)
            setTextColor(0xFF142B4A.toInt())
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "Asistente para el flujo de compra de divisas"
            textSize = 16f
            setTextColor(0xFF425466.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 28)
        }

        status = TextView(this).apply {
            text = "Estado: detenido"
            textSize = 16f
            setTextColor(0xFF263238.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 18, 0, 18)
        }

        startButton = Button(this).apply {
            text = "INICIAR GUÍA"
            textSize = 16f
            setOnClickListener {
                status.text = "Estado: guía iniciada"
                text = "DETENER GUÍA"
                Toast.makeText(
                    this@MainActivity,
                    "Guía lista. Revisa cada dato directamente en el banco.",
                    Toast.LENGTH_LONG
                ).show()
                setOnClickListener {
                    status.text = "Estado: detenido"
                    text = "INICIAR GUÍA"
                    setOnClickListener { startGuide() }
                }
            }
        }

        val safety = TextView(this).apply {
            text = "Por seguridad, esta aplicación no introduce claves ni códigos y no confirma compras. Verifica los datos y realiza manualmente cualquier operación en el canal oficial del banco."
            textSize = 14f
            setTextColor(0xFF5B6573.toInt())
            setPadding(4, 28, 4, 0)
        }

        root.addView(title, matchWidth())
        root.addView(subtitle, matchWidth())
        root.addView(status, matchWidth())
        root.addView(startButton, matchWidth())
        root.addView(safety, matchWidth())
        setContentView(root)
    }

    private fun startGuide() {
        status.text = "Estado: guía iniciada"
        startButton.text = "DETENER GUÍA"
        startButton.setOnClickListener {
            status.text = "Estado: detenido"
            startButton.text = "INICIAR GUÍA"
            startButton.setOnClickListener { startGuide() }
        }
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
}
