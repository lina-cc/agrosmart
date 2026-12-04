package com.agrosmart.iot

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.agrosmart.iot.data.AgroSmartDbHelper
import com.agrosmart.iot.security.SessionManager

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var navigationRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val tvStatus = findViewById<TextView>(R.id.tvSplashStatus)

        // Inicializa base SQLite segura y verifica sesión cifrada en KeyStore
        val dbHelper = AgroSmartDbHelper(this)
        dbHelper.readableDatabase
        val sessionManager = SessionManager(this)
        val activeSession = sessionManager.getActiveSession()

        tvStatus.text = if (activeSession != null) {
            "Sesión cifrada válida (${activeSession.username}). Cargando panel..."
        } else {
            "KeyStore ISO 27400 listo. Iniciando autenticación..."
        }

        val runnable = Runnable {
            val target = if (activeSession != null) MainActivity::class.java else LoginActivity::class.java
            startActivity(Intent(this, target))
            finish()
        }
        navigationRunnable = runnable
        handler.postDelayed(runnable, 1300L)
    }

    override fun onDestroy() {
        super.onDestroy()
        navigationRunnable?.let { handler.removeCallbacks(it) }
    }
}
