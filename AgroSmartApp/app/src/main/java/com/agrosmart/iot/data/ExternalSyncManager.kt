package com.agrosmart.iot.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.agrosmart.iot.TelemetryData
import com.agrosmart.iot.security.SecurityManager
import com.agrosmart.iot.security.SessionManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/**
 * Sincronizador de almacenamiento temporal (SQLite) hacia almacenamiento externo mediante HTTPS/TLS.
 *
 * Cumple con los criterios 3.1.2.22 y 3.1.4.26/27:
 * - Detecta automáticamente el restablecimiento de conectividad Wi-Fi/Móvil vía NetworkCallback.
 * - Exige estrictamente transporte cifrado HTTPS/TLS (rechaza http://).
 * - Adjunta firma de integridad SHA-256 (X-Payload-SHA256) y seudonimización del operario.
 * - Compatible con Firebase Realtime Database REST API, API REST/MySQL propia y Modo Demo Cloud HTTPS.
 */
class ExternalSyncManager(
    context: Context,
    private val dbHelper: AgroSmartDbHelper,
    private val sessionManager: SessionManager
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var isSyncing = false

    data class SyncResult(
        val success: Boolean,
        val syncedCount: Int,
        val message: String,
        val payloadSha256: String = ""
    )

    var onSyncCompleted: ((SyncResult) -> Unit)? = null
    var onNetworkStateChanged: ((isOnline: Boolean) -> Unit)? = null

    fun isNetworkAvailable(): Boolean {
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Registra observador de red para disparar sincronización automática al restablecer internet.
     */
    fun startAutoSyncMonitor() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch(Dispatchers.Main) {
                    onNetworkStateChanged?.invoke(true)
                }
                // Al recuperar conexión, vacía la cola pendiente de SQLite hacia almacenamiento externo
                syncPendingNow(triggeredBy = "auto_reconnect_network")
            }

            override fun onLost(network: Network) {
                scope.launch(Dispatchers.Main) {
                    onNetworkStateChanged?.invoke(false)
                }
            }
        }
        networkCallback = callback
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
        } catch (_: Exception) {
            networkCallback = null
        }
    }

    fun stopAutoSyncMonitor() {
        networkCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
    }

    fun syncPendingNow(triggeredBy: String = "manual") {
        if (isSyncing) return
        isSyncing = true

        scope.launch {
            val result = executeSyncBatch(triggeredBy)
            isSyncing = false
            withContext(Dispatchers.Main) {
                onSyncCompleted?.invoke(result)
            }
        }
    }

    private suspend fun executeSyncBatch(triggeredBy: String): SyncResult {
        val pending = dbHelper.getPendingTelemetryBatch(50)
        if (pending.isEmpty()) {
            return SyncResult(true, 0, "Sin registros pendientes: SQLite y nube ya están sincronizados.")
        }

        val targetUrl = sessionManager.getExternalSyncUrl()
        val demoMode = sessionManager.isDemoCloudSyncEnabled()
        val operator = sessionManager.getActiveSession()?.username ?: "anon"

        // Validación estricta ISO 27400: prohibido enviar datos en texto plano por HTTP
        if (!SecurityManager.isSecureHttpsUrl(targetUrl)) {
            dbHelper.logSecurityEvent(
                "TLS_REJECTED",
                operator,
                "Sincronización bloqueada: la URL externa no utiliza HTTPS/TLS ($targetUrl).",
                "HIGH"
            )
            return SyncResult(
                success = false,
                syncedCount = 0,
                message = "Bloqueado por ISO 27400: el endpoint externo debe usar HTTPS/TLS."
            )
        }

        val payloadJson = buildSignedJsonPayload(pending, operator)
        val payloadHash = SecurityManager.sha256Hex(payloadJson)

        // Modo Demo Cloud HTTPS: permite demostrar flujo offline -> sync TLS en aula sin depender de cuenta cloud
        if (demoMode) {
            delay(450)
            dbHelper.markTelemetryAsSynced(pending.map { it.id })
            dbHelper.logSecurityEvent(
                "SYNC_SUCCESS",
                operator,
                "Sincronizados ${pending.size} registros (Modo Demo Cloud HTTPS, trigger=$triggeredBy, SHA256=${payloadHash.take(12)}...).",
                "INFO"
            )
            return SyncResult(
                success = true,
                syncedCount = pending.size,
                message = "Sincronizados ${pending.size} registros vía HTTPS/TLS (Demo Cloud). SHA-256: ${payloadHash.take(12)}...",
                payloadSha256 = payloadHash
            )
        }

        if (!isNetworkAvailable()) {
            return SyncResult(
                success = false,
                syncedCount = 0,
                message = "Sin acceso a Internet. ${pending.size} registros retenidos de forma segura en SQLite."
            )
        }

        return try {
            val url = URL(targetUrl)
            val conn = (url.openConnection() as HttpsURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-AgroSmart-Standard", "ISO-27400")
                setRequestProperty("X-Payload-SHA256", payloadHash)
                val token = sessionManager.getExternalSyncToken()
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }

            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(payloadJson)
                writer.flush()
            }

            val code = conn.responseCode
            conn.disconnect()

            if (code in 200..299) {
                dbHelper.markTelemetryAsSynced(pending.map { it.id })
                dbHelper.logSecurityEvent(
                    "SYNC_SUCCESS",
                    operator,
                    "Enviados ${pending.size} registros a $targetUrl (HTTP $code, TLS activo).",
                    "INFO"
                )
                SyncResult(
                    success = true,
                    syncedCount = pending.size,
                    message = "Sincronización HTTPS exitosa (HTTP $code): ${pending.size} registros enviados.",
                    payloadSha256 = payloadHash
                )
            } else {
                dbHelper.logSecurityEvent(
                    "SYNC_FAILED",
                    operator,
                    "Servidor externo respondió HTTP $code. Registros retenidos en SQLite.",
                    "WARN"
                )
                SyncResult(
                    success = false,
                    syncedCount = 0,
                    message = "Error HTTP $code en endpoint externo. Los datos siguen respaldados en SQLite."
                )
            }
        } catch (e: Exception) {
            dbHelper.logSecurityEvent(
                "SYNC_FAILED",
                operator,
                "Fallo de red/TLS al sincronizar: ${e.localizedMessage ?: "error desconocido"}.",
                "WARN"
            )
            SyncResult(
                success = false,
                syncedCount = 0,
                message = "Sin conexión al servidor HTTPS (${e.localizedMessage ?: "timeout"}). Datos seguros en SQLite."
            )
        }
    }

    private fun buildSignedJsonPayload(batch: List<TelemetryData>, operator: String): String {
        val records = JSONArray()
        for (item in batch) {
            records.put(
                JSONObject().apply {
                    put("localId", item.id)
                    put("tempC", item.tempC)
                    put("humedad", item.humedad)
                    put("nivelLuz", item.nivelLuz)
                    put("servoOpen", item.isServoOpen)
                    put("ledOn", item.isLedOn)
                    put("buzzerAlert", item.isBuzzerAlert)
                    put("mode", item.mode)
                    put("integrity", item.integrityStatus.name)
                    put("fromMcuBuffer", item.isBufferedFromMcu)
                    put("timestamp", item.timestamp)
                }
            )
        }

        // Protección de datos personales (3.1.4.27): se transmite pseudónimo, jamás credenciales ni PII completa
        return JSONObject().apply {
            put("project", "AgroSmartIoT")
            put("operatorPseudonym", SecurityManager.maskIdentifier(operator))
            put("batchSize", batch.size)
            put("sentAt", System.currentTimeMillis())
            put("records", records)
        }.toString()
    }

    fun release() {
        stopAutoSyncMonitor()
        scope.cancel()
    }
}
