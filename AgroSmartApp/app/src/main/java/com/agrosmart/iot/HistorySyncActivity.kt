package com.agrosmart.iot

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.agrosmart.iot.data.AgroSmartDbHelper
import com.agrosmart.iot.data.ExternalSyncManager
import com.agrosmart.iot.security.SessionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistorySyncActivity : AppCompatActivity() {

    private lateinit var dbHelper: AgroSmartDbHelper
    private lateinit var sessionManager: SessionManager
    private lateinit var syncManager: ExternalSyncManager

    private lateinit var tvStorageStats: TextView
    private lateinit var progressBufferCapacity: ProgressBar
    private lateinit var tvNetworkBadge: TextView
    private lateinit var etSyncUrl: TextInputEditText
    private lateinit var switchDemoCloud: SwitchMaterial
    private lateinit var btnSyncNow: MaterialButton
    private lateinit var btnExportAuditJson: MaterialButton
    private lateinit var tvSyncStatusDetail: TextView
    private lateinit var btnTabTelemetry: MaterialButton
    private lateinit var btnTabAudit: MaterialButton
    private lateinit var btnTabCommands: MaterialButton
    private lateinit var tvHistoryContent: TextView

    private var activeTab = 0 // 0=Telemetría, 1=Auditoría ISO 27400, 2=Comandos TX
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_history_sync)

        dbHelper = AgroSmartDbHelper(this)
        sessionManager = SessionManager(this)
        syncManager = ExternalSyncManager(this, dbHelper, sessionManager)

        findViewById<MaterialButton>(R.id.btnBackHistory).setOnClickListener { finish() }
        tvStorageStats = findViewById(R.id.tvStorageStats)
        progressBufferCapacity = findViewById(R.id.progressBufferCapacity)
        tvNetworkBadge = findViewById(R.id.tvNetworkBadge)
        etSyncUrl = findViewById(R.id.etSyncUrl)
        switchDemoCloud = findViewById(R.id.switchDemoCloud)
        btnSyncNow = findViewById(R.id.btnSyncNow)
        btnExportAuditJson = findViewById(R.id.btnExportAuditJson)
        tvSyncStatusDetail = findViewById(R.id.tvSyncStatusDetail)
        btnTabTelemetry = findViewById(R.id.btnTabTelemetry)
        btnTabAudit = findViewById(R.id.btnTabAudit)
        btnTabCommands = findViewById(R.id.btnTabCommands)
        tvHistoryContent = findViewById(R.id.tvHistoryContent)

        etSyncUrl.setText(sessionManager.getExternalSyncUrl())
        switchDemoCloud.isChecked = sessionManager.isDemoCloudSyncEnabled()

        switchDemoCloud.setOnCheckedChangeListener { _, isChecked ->
            sessionManager.setDemoCloudSyncEnabled(isChecked)
        }

        btnSyncNow.setOnClickListener {
            val url = etSyncUrl.text?.toString().orEmpty().trim()
            sessionManager.setExternalSyncUrl(url)
            tvSyncStatusDetail.text = "Sincronizando lote SQLite vía HTTPS/TLS..."
            syncManager.syncPendingNow("manual_ui")
        }

        btnExportAuditJson.setOnClickListener {
            val json = dbHelper.exportAuditReportJson()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("AgroSmart_Audit_ISO27400", json))
            AlertDialog.Builder(this)
                .setTitle("Auditoría JSON (Firmada SHA-256)")
                .setMessage(json.take(1800) + if (json.length > 1800) "\n... (copiado íntegro al portapapeles)" else "")
                .setPositiveButton("OK", null)
                .show()
            Toast.makeText(this, "Reporte JSON copiado al portapapeles.", Toast.LENGTH_SHORT).show()
        }

        btnTabTelemetry.setOnClickListener {
            activeTab = 0
            renderActiveTab()
        }
        btnTabAudit.setOnClickListener {
            activeTab = 1
            renderActiveTab()
        }
        btnTabCommands.setOnClickListener {
            activeTab = 2
            renderActiveTab()
        }

        syncManager.onSyncCompleted = { result ->
            tvSyncStatusDetail.text = if (result.success) "✅ ${result.message}" else "⚠️ ${result.message}"
            refreshAll()
        }
        syncManager.onNetworkStateChanged = { isOnline ->
            updateNetworkBadge(isOnline)
        }

        syncManager.startAutoSyncMonitor()
        refreshAll()
    }

    private fun refreshAll() {
        val m = dbHelper.getStorageMetrics()
        val kb = m.dbSizeBytes / 1024.0
        tvStorageStats.text = String.format(
            Locale.getDefault(),
            "Registros: %d / %d • Pendientes: %d • Sincronizados: %d • DB: %.1f KB",
            m.totalTelemetry, m.maxBufferRecords, m.pendingSync, m.syncedCount, kb
        )
        progressBufferCapacity.progress = m.fillPercent
        updateNetworkBadge(syncManager.isNetworkAvailable())
        renderActiveTab()
    }

    private fun updateNetworkBadge(isOnline: Boolean) {
        if (isOnline) {
            tvNetworkBadge.text = "Red: ONLINE"
            tvNetworkBadge.setTextColor(Color.parseColor("#2E7D32"))
        } else {
            tvNetworkBadge.text = "Red: OFFLINE"
            tvNetworkBadge.setTextColor(Color.parseColor("#D32F2F"))
        }
    }

    private fun renderActiveTab() {
        when (activeTab) {
            0 -> {
                val rows = dbHelper.getRecentTelemetry(40)
                if (rows.isEmpty()) {
                    tvHistoryContent.text = "Sin telemetría registrada aún en SQLite.\nConecte Bluetooth o active Simulación."
                } else {
                    val sb = StringBuilder()
                    for (r in rows) {
                        val tStr = timeFmt.format(Date(r.timestamp))
                        val syncTag = if (r.synced) "CLOUD" else "LOCAL"
                        val bufTag = if (r.isBufferedFromMcu) "[BUF]" else ""
                        sb.append("[$tStr][$syncTag]$bufTag T:${r.tempC}C H:${r.humedad}% L:${r.nivelLuz} | ${r.mode} | ${r.integrityStatus.label}\n")
                    }
                    tvHistoryContent.text = sb.toString()
                }
            }
            1 -> {
                val logs = dbHelper.getRecentAuditLogs(40)
                val sb = StringBuilder()
                for (a in logs) {
                    val tStr = timeFmt.format(Date(a.timestamp))
                    sb.append("[$tStr][${a.severity}] ${a.eventType} (${a.username}): ${a.detail}\n")
                }
                tvHistoryContent.text = sb.toString().ifBlank { "Sin eventos de auditoría." }
            }
            2 -> {
                val cmds = dbHelper.getRecentCommands(40)
                val sb = StringBuilder()
                for (c in cmds) {
                    val tStr = timeFmt.format(Date(c.timestamp))
                    sb.append("[$tStr][${c.ackStatus}] (${c.username}) ${c.commandCode}\n  ${c.rawFrame}\n")
                }
                tvHistoryContent.text = sb.toString().ifBlank { "Sin comandos enviados aún." }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        syncManager.release()
        dbHelper.close()
    }
}
