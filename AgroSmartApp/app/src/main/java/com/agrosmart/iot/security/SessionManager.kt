package com.agrosmart.iot.security

import android.content.Context
import android.content.SharedPreferences

/**
 * Gestiona la sesión autenticada del usuario y las preferencias cifradas con AES-256-GCM (KeyStore).
 * Aplica control de acceso basado en roles (RBAC) y expiración por inactividad (ISO/IEC 27400).
 */
class SessionManager(context: Context) {

    companion object {
        private const val PREFS_NAME = "agrosmart_secure_prefs"
        private const val KEY_USERNAME = "enc_username"
        private const val KEY_FULL_NAME = "enc_full_name"
        private const val KEY_ROLE = "enc_role"
        private const val KEY_SESSION_TOKEN = "enc_session_token"
        private const val KEY_LAST_ACTIVITY = "last_activity_ms"
        private const val KEY_LAST_BT_MAC = "enc_last_bt_mac"
        private const val KEY_LAST_BT_NAME = "enc_last_bt_name"
        private const val KEY_SYNC_URL = "enc_sync_url"
        private const val KEY_SYNC_TOKEN = "enc_sync_token"
        private const val KEY_DEMO_CLOUD = "demo_cloud_sync"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_POWER_PROFILE = "power_profile"

        const val ROLE_ADMIN = "ADMIN"
        const val ROLE_OPERARIO = "OPERARIO"

        // Expiración de sesión por inactividad: 15 minutos
        const val SESSION_TIMEOUT_MS = 15 * 60 * 1000L
        const val DEFAULT_DEMO_HTTPS_URL = "https://agrosmart-iot-default-rtdb.firebaseio.com/telemetry.json"
    }

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    data class UserSession(
        val username: String,
        val fullName: String,
        val role: String,
        val sessionToken: String
    ) {
        val isAdmin: Boolean get() = role == ROLE_ADMIN
    }

    fun startSession(username: String, fullName: String, role: String): UserSession {
        val token = SecurityManager.generateSessionToken()
        prefs.edit()
            .putString(KEY_USERNAME, SecurityManager.encryptSensitive(username))
            .putString(KEY_FULL_NAME, SecurityManager.encryptSensitive(fullName))
            .putString(KEY_ROLE, SecurityManager.encryptSensitive(role))
            .putString(KEY_SESSION_TOKEN, SecurityManager.encryptSensitive(token))
            .putLong(KEY_LAST_ACTIVITY, System.currentTimeMillis())
            .apply()
        return UserSession(username, fullName, role, token)
    }

    fun getActiveSession(): UserSession? {
        val encUser = prefs.getString(KEY_USERNAME, null) ?: return null
        val encToken = prefs.getString(KEY_SESSION_TOKEN, null) ?: return null
        val lastActivity = prefs.getLong(KEY_LAST_ACTIVITY, 0L)
        if (System.currentTimeMillis() - lastActivity > SESSION_TIMEOUT_MS) {
            clearSession()
            return null
        }

        val username = SecurityManager.decryptSensitive(encUser)
        val fullName = SecurityManager.decryptSensitive(prefs.getString(KEY_FULL_NAME, "") ?: "")
        val role = SecurityManager.decryptSensitive(prefs.getString(KEY_ROLE, "") ?: "")
        val token = SecurityManager.decryptSensitive(encToken)
        if (username.isBlank() || token.isBlank()) return null

        return UserSession(
            username = username,
            fullName = fullName.ifBlank { username },
            role = role.ifBlank { ROLE_OPERARIO },
            sessionToken = token
        )
    }

    fun touchActivity() {
        if (prefs.contains(KEY_SESSION_TOKEN)) {
            prefs.edit().putLong(KEY_LAST_ACTIVITY, System.currentTimeMillis()).apply()
        }
    }

    fun clearSession() {
        prefs.edit()
            .remove(KEY_USERNAME)
            .remove(KEY_FULL_NAME)
            .remove(KEY_ROLE)
            .remove(KEY_SESSION_TOKEN)
            .remove(KEY_LAST_ACTIVITY)
            .apply()
    }

    fun saveLastBluetoothDevice(name: String, address: String) {
        prefs.edit()
            .putString(KEY_LAST_BT_NAME, SecurityManager.encryptSensitive(name))
            .putString(KEY_LAST_BT_MAC, SecurityManager.encryptSensitive(address))
            .apply()
    }

    fun getLastBluetoothDevice(): Pair<String, String>? {
        val encMac = prefs.getString(KEY_LAST_BT_MAC, null) ?: return null
        val mac = SecurityManager.decryptSensitive(encMac)
        if (mac.isBlank()) return null
        val name = SecurityManager.decryptSensitive(prefs.getString(KEY_LAST_BT_NAME, "") ?: "")
        return Pair(name.ifBlank { "Módulo IoT" }, mac)
    }

    fun getExternalSyncUrl(): String {
        val enc = prefs.getString(KEY_SYNC_URL, null) ?: return DEFAULT_DEMO_HTTPS_URL
        return SecurityManager.decryptSensitive(enc).ifBlank { DEFAULT_DEMO_HTTPS_URL }
    }

    fun setExternalSyncUrl(url: String) {
        prefs.edit().putString(KEY_SYNC_URL, SecurityManager.encryptSensitive(url.trim())).apply()
    }

    fun getExternalSyncToken(): String {
        val enc = prefs.getString(KEY_SYNC_TOKEN, null) ?: return ""
        return SecurityManager.decryptSensitive(enc)
    }

    fun setExternalSyncToken(token: String) {
        prefs.edit().putString(KEY_SYNC_TOKEN, SecurityManager.encryptSensitive(token.trim())).apply()
    }

    fun isDemoCloudSyncEnabled(): Boolean = prefs.getBoolean(KEY_DEMO_CLOUD, true)

    fun setDemoCloudSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEMO_CLOUD, enabled).apply()
    }

    fun isAutoReconnectEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_RECONNECT, true)

    fun setAutoReconnectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun getPowerProfileName(): String = prefs.getString(KEY_POWER_PROFILE, "NORMAL") ?: "NORMAL"

    fun setPowerProfileName(profile: String) {
        prefs.edit().putString(KEY_POWER_PROFILE, profile).apply()
    }
}
