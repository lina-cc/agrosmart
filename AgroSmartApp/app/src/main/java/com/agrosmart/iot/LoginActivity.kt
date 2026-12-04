package com.agrosmart.iot

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.agrosmart.iot.data.AgroSmartDbHelper
import com.agrosmart.iot.security.SessionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class LoginActivity : AppCompatActivity() {

    private lateinit var dbHelper: AgroSmartDbHelper
    private lateinit var sessionManager: SessionManager

    private lateinit var etUsername: TextInputEditText
    private lateinit var etPassword: TextInputEditText
    private lateinit var tvLoginFeedback: TextView
    private lateinit var btnLogin: MaterialButton
    private lateinit var btnOpenRegister: MaterialButton
    private lateinit var btnFillAdmin: MaterialButton
    private lateinit var btnFillOperario: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)

        dbHelper = AgroSmartDbHelper(this)
        sessionManager = SessionManager(this)

        // Si ya existe sesión activa no expirada, entra directo al dashboard
        if (sessionManager.getActiveSession() != null) {
            goToDashboard()
            return
        }

        etUsername = findViewById(R.id.etUsername)
        etPassword = findViewById(R.id.etPassword)
        tvLoginFeedback = findViewById(R.id.tvLoginFeedback)
        btnLogin = findViewById(R.id.btnLogin)
        btnOpenRegister = findViewById(R.id.btnOpenRegister)
        btnFillAdmin = findViewById(R.id.btnFillAdmin)
        btnFillOperario = findViewById(R.id.btnFillOperario)

        btnLogin.setOnClickListener { attemptLogin() }
        btnOpenRegister.setOnClickListener { showRegisterDialog() }

        btnFillAdmin.setOnClickListener {
            etUsername.setText("admin")
            etPassword.setText("AgroAdmin2026!")
            tvLoginFeedback.visibility = View.GONE
        }

        btnFillOperario.setOnClickListener {
            etUsername.setText("operario")
            etPassword.setText("Campo2026!")
            tvLoginFeedback.visibility = View.GONE
        }
    }

    private fun attemptLogin() {
        val username = etUsername.text?.toString().orEmpty()
        val password = etPassword.text?.toString().orEmpty()

        val result = dbHelper.authenticateUser(username, password)
        if (result.success) {
            tvLoginFeedback.visibility = View.GONE
            sessionManager.startSession(result.username, result.fullName, result.role)
            Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
            goToDashboard()
        } else {
            tvLoginFeedback.text = "⚠️ ${result.message}"
            tvLoginFeedback.visibility = View.VISIBLE
        }
    }

    private fun showRegisterDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val etNewUser = EditText(this).apply {
            hint = "Nombre de usuario (ej. tecnico1)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val etFullName = EditText(this).apply {
            hint = "Nombre completo"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME
        }
        val etNewPassword = EditText(this).apply {
            hint = "Contraseña robusta (8+ car., Mayús, 0-9, símbolo)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val roleSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@LoginActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf(SessionManager.ROLE_OPERARIO, SessionManager.ROLE_ADMIN)
            )
        }
        val tvPolicy = TextView(this).apply {
            text = "Política ISO 27400: mín. 8 caracteres, mayúscula, minúscula, número y símbolo."
            textSize = 11f
            setPadding(0, 12, 0, 0)
        }

        container.addView(etNewUser)
        container.addView(etFullName)
        container.addView(etNewPassword)
        container.addView(roleSpinner)
        container.addView(tvPolicy)

        AlertDialog.Builder(this)
            .setTitle("Registrar Usuario (SQLite PBKDF2)")
            .setView(container)
            .setPositiveButton("Registrar") { _, _ ->
                val user = etNewUser.text.toString()
                val name = etFullName.text.toString()
                val pwd = etNewPassword.text.toString()
                val role = roleSpinner.selectedItem.toString()

                val (ok, msg) = dbHelper.registerUser(user, name, role, pwd)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (ok) {
                    etUsername.setText(user.trim().lowercase())
                    etPassword.setText("")
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun goToDashboard() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        dbHelper.close()
    }
}
