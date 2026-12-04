package com.agrosmart.iot.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.agrosmart.iot.TelemetryData
import com.agrosmart.iot.protocol.TelemetryProtocol
import com.agrosmart.iot.security.SecurityManager
import com.agrosmart.iot.security.SessionManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistencia local SQLite con almacenamiento temporal FIFO (buffer offline),
 * autenticación cifrada con PBKDF2-HMAC-SHA256 + protección contra fuerza bruta
 * y bitácora de auditoría ISO/IEC 27400.
 */
class AgroSmartDbHelper(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        const val DATABASE_NAME = "agrosmart_secure.db"
        const val DATABASE_VERSION = 1

        // Capacidad máxima controlada del buffer temporal móvil (5.000 lecturas ~ 500 KB)
        const val MAX_BUFFER_RECORDS = 5000
        const val MAX_FAILED_ATTEMPTS = 5
        const val LOCKOUT_DURATION_MS = 30_000L

        // Tablas
        const val TABLE_USERS = "users"
        const val TABLE_TELEMETRY = "telemetry_buffer"
        const val TABLE_COMMANDS = "command_log"
        const val TABLE_AUDIT = "security_audit_log"
    }

    data class AuthResult(
        val success: Boolean,
        val username: String = "",
        val fullName: String = "",
        val role: String = "",
        val message: String = "",
        val lockedRemainingSeconds: Long = 0L
    )

    data class StorageMetrics(
        val totalTelemetry: Int,
        val pendingSync: Int,
        val syncedCount: Int,
        val totalCommands: Int,
        val totalAuditEvents: Int,
        val dbSizeBytes: Long,
        val maxBufferRecords: Int = MAX_BUFFER_RECORDS
    ) {
        val fillPercent: Int
            get() = ((totalTelemetry * 100) / maxBufferRecords).coerceIn(0, 100)
    }

    data class CommandRecord(
        val id: Long,
        val username: String,
        val commandCode: String,
        val rawFrame: String,
        val ackStatus: String,
        val timestamp: Long
    )

    data class AuditRecord(
        val id: Long,
        val eventType: String,
        val username: String,
        val detail: String,
        val severity: String,
        val timestamp: Long
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_USERS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE,
                full_name TEXT NOT NULL,
                role TEXT NOT NULL,
                password_hash TEXT NOT NULL,
                salt TEXT NOT NULL,
                failed_attempts INTEGER NOT NULL DEFAULT 0,
                locked_until INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_TELEMETRY (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                temp_c INTEGER NOT NULL,
                humedad INTEGER NOT NULL,
                nivel_luz INTEGER NOT NULL,
                servo_open INTEGER NOT NULL,
                led_on INTEGER NOT NULL,
                buzzer_alert INTEGER NOT NULL,
                mode TEXT NOT NULL,
                source_device TEXT NOT NULL,
                integrity_status TEXT NOT NULL,
                is_buffered_mcu INTEGER NOT NULL DEFAULT 0,
                timestamp INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0,
                synced_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_telemetry_synced ON $TABLE_TELEMETRY(synced, timestamp)")

        db.execSQL(
            """
            CREATE TABLE $TABLE_COMMANDS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL,
                command_code TEXT NOT NULL,
                raw_frame TEXT NOT NULL,
                ack_status TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_AUDIT (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                event_type TEXT NOT NULL,
                username TEXT NOT NULL,
                detail TEXT NOT NULL,
                severity TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // Semilla inicial de cuentas verificadas (contraseñas jamás almacenadas en texto plano)
        seedDefaultUser(db, "admin", "Oscar Hernández (Admin)", SessionManager.ROLE_ADMIN, "AgroAdmin2026!")
        seedDefaultUser(db, "operario", "Catalina Caris (Operario)", SessionManager.ROLE_OPERARIO, "Campo2026!")

        insertAuditInternal(
            db,
            "DB_INITIALIZED",
            "system",
            "Base SQLite segura creada con usuarios por defecto cifrados PBKDF2-HMAC-SHA256.",
            "INFO"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_USERS")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_TELEMETRY")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_COMMANDS")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_AUDIT")
        onCreate(db)
    }

    private fun seedDefaultUser(
        db: SQLiteDatabase,
        username: String,
        fullName: String,
        role: String,
        rawPassword: String
    ) {
        val (hash, salt) = SecurityManager.hashPassword(rawPassword)
        val cv = ContentValues().apply {
            put("username", username.lowercase())
            put("full_name", fullName)
            put("role", role)
            put("password_hash", hash)
            put("salt", salt)
            put("failed_attempts", 0)
            put("locked_until", 0L)
            put("created_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict(TABLE_USERS, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /**
     * Autentica al usuario mediante consultas parametrizadas (anti SQL-Injection),
     * verificación PBKDF2 en tiempo constante y bloqueo temporal ante fuerza bruta.
     */
    fun authenticateUser(usernameInput: String, passwordInput: String): AuthResult {
        val username = usernameInput.trim().lowercase()
        if (username.isEmpty() || passwordInput.isEmpty()) {
            return AuthResult(false, message = "Ingrese usuario y contraseña.")
        }

        val db = writableDatabase
        val cursor = db.query(
            TABLE_USERS,
            arrayOf("id", "username", "full_name", "role", "password_hash", "salt", "failed_attempts", "locked_until"),
            "username = ?",
            arrayOf(username),
            null,
            null,
            null
        )

        cursor.use { c ->
            if (!c.moveToFirst()) {
                logSecurityEvent("LOGIN_FAILED", SecurityManager.maskIdentifier(username), "Usuario inexistente.", "WARN")
                return AuthResult(false, message = "Credenciales inválidas.")
            }

            val id = c.getLong(0)
            val dbUser = c.getString(1)
            val fullName = c.getString(2)
            val role = c.getString(3)
            val storedHash = c.getString(4)
            val storedSalt = c.getString(5)
            val failedAttempts = c.getInt(6)
            val lockedUntil = c.getLong(7)
            val now = System.currentTimeMillis()

            if (lockedUntil > now) {
                val remaining = ((lockedUntil - now) / 1000L) + 1
                logSecurityEvent("ACCOUNT_LOCKED", dbUser, "Intento durante bloqueo activo (${remaining}s).", "HIGH")
                return AuthResult(
                    success = false,
                    message = "Cuenta bloqueada temporalmente por seguridad. Espere ${remaining}s.",
                    lockedRemainingSeconds = remaining
                )
            }

            val valid = SecurityManager.verifyPassword(passwordInput, storedHash, storedSalt)
            if (valid) {
                val resetValues = ContentValues().apply {
                    put("failed_attempts", 0)
                    put("locked_until", 0L)
                }
                db.update(TABLE_USERS, resetValues, "id = ?", arrayOf(id.toString()))
                logSecurityEvent("LOGIN_SUCCESS", dbUser, "Acceso concedido con rol $role.", "INFO")
                return AuthResult(
                    success = true,
                    username = dbUser,
                    fullName = fullName,
                    role = role,
                    message = "Bienvenido, $fullName"
                )
            } else {
                val nextAttempts = failedAttempts + 1
                val nextLockUntil = if (nextAttempts >= MAX_FAILED_ATTEMPTS) now + LOCKOUT_DURATION_MS else 0L
                val updateValues = ContentValues().apply {
                    put("failed_attempts", if (nextAttempts >= MAX_FAILED_ATTEMPTS) 0 else nextAttempts)
                    put("locked_until", nextLockUntil)
                }
                db.update(TABLE_USERS, updateValues, "id = ?", arrayOf(id.toString()))

                return if (nextLockUntil > 0L) {
                    logSecurityEvent("ACCOUNT_LOCKED", dbUser, "Cuenta bloqueada 30s tras $MAX_FAILED_ATTEMPTS fallos.", "HIGH")
                    AuthResult(
                        success = false,
                        message = "Demasiados intentos fallidos. Cuenta bloqueada por 30 segundos.",
                        lockedRemainingSeconds = 30L
                    )
                } else {
                    val left = MAX_FAILED_ATTEMPTS - nextAttempts
                    logSecurityEvent("LOGIN_FAILED", dbUser, "Contraseña incorrecta (restan $left intentos).", "WARN")
                    AuthResult(false, message = "Credenciales inválidas. Intentos restantes: $left.")
                }
            }
        }
    }

    /**
     * Registra un nuevo usuario validando política de contraseña segura (ISO 27400).
     */
    fun registerUser(
        usernameInput: String,
        fullNameInput: String,
        role: String,
        passwordInput: String
    ): Pair<Boolean, String> {
        val username = usernameInput.trim().lowercase()
        val fullName = fullNameInput.trim()

        if (username.length < 3 || !username.all { it.isLetterOrDigit() || it == '_' || it == '.' }) {
            return Pair(false, "El usuario debe tener al menos 3 caracteres alfanuméricos.")
        }
        if (fullName.length < 3) {
            return Pair(false, "Ingrese nombre completo válido.")
        }

        val pwdCheck = SecurityManager.validatePasswordPolicy(passwordInput)
        if (!pwdCheck.isValid) {
            return Pair(false, pwdCheck.message)
        }

        val safeRole = if (role == SessionManager.ROLE_ADMIN) SessionManager.ROLE_ADMIN else SessionManager.ROLE_OPERARIO
        val (hash, salt) = SecurityManager.hashPassword(passwordInput)
        val cv = ContentValues().apply {
            put("username", username)
            put("full_name", fullName)
            put("role", safeRole)
            put("password_hash", hash)
            put("salt", salt)
            put("failed_attempts", 0)
            put("locked_until", 0L)
            put("created_at", System.currentTimeMillis())
        }

        return try {
            val rowId = writableDatabase.insertOrThrow(TABLE_USERS, null, cv)
            if (rowId > 0) {
                logSecurityEvent("USER_REGISTERED", username, "Nuevo usuario registrado con rol $safeRole.", "INFO")
                Pair(true, "Usuario '$username' creado con cifrado PBKDF2-SHA256.")
            } else {
                Pair(false, "No fue posible registrar el usuario.")
            }
        } catch (_: Exception) {
            Pair(false, "El nombre de usuario '$username' ya existe.")
        }
    }

    /**
     * Inserta telemetría en el almacenamiento temporal local (SQLite) aplicando poda FIFO si supera el límite.
     */
    fun insertTelemetry(data: TelemetryData): Long {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("temp_c", data.tempC)
            put("humedad", data.humedad)
            put("nivel_luz", data.nivelLuz)
            put("servo_open", if (data.isServoOpen) 1 else 0)
            put("led_on", if (data.isLedOn) 1 else 0)
            put("buzzer_alert", if (data.isBuzzerAlert) 1 else 0)
            put("mode", data.mode)
            put("source_device", data.sourceDevice)
            put("integrity_status", data.integrityStatus.name)
            put("is_buffered_mcu", if (data.isBufferedFromMcu) 1 else 0)
            put("timestamp", data.timestamp)
            put("synced", if (data.synced) 1 else 0)
            put("synced_at", 0L)
        }
        val id = db.insert(TABLE_TELEMETRY, null, cv)
        pruneBufferIfNeeded(db)
        return id
    }

    private fun pruneBufferIfNeeded(db: SQLiteDatabase) {
        val total = countRows(db, TABLE_TELEMETRY)
        if (total > MAX_BUFFER_RECORDS) {
            val excess = total - MAX_BUFFER_RECORDS
            // Elimina primero registros ya sincronizados; si siguen faltando, aplica FIFO por antigüedad
            db.execSQL(
                """
                DELETE FROM $TABLE_TELEMETRY WHERE id IN (
                    SELECT id FROM $TABLE_TELEMETRY
                    ORDER BY synced DESC, timestamp ASC
                    LIMIT ?
                )
                """.trimIndent(),
                arrayOf(excess)
            )
        }
    }

    fun getRecentTelemetry(limit: Int = 50): List<TelemetryData> {
        val list = mutableListOf<TelemetryData>()
        val cursor = readableDatabase.query(
            TABLE_TELEMETRY,
            null,
            null,
            null,
            null,
            null,
            "timestamp DESC",
            limit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val integrityName = c.getString(c.getColumnIndexOrThrow("integrity_status"))
                val integrity = try {
                    TelemetryProtocol.IntegrityStatus.valueOf(integrityName)
                } catch (_: Exception) {
                    TelemetryProtocol.IntegrityStatus.LEGACY_UNVERIFIED
                }
                list.add(
                    TelemetryData(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        tempC = c.getInt(c.getColumnIndexOrThrow("temp_c")),
                        humedad = c.getInt(c.getColumnIndexOrThrow("humedad")),
                        nivelLuz = c.getInt(c.getColumnIndexOrThrow("nivel_luz")),
                        servoStateOverride = c.getInt(c.getColumnIndexOrThrow("servo_open")) == 1,
                        ledStateOverride = c.getInt(c.getColumnIndexOrThrow("led_on")) == 1,
                        buzzerStateOverride = c.getInt(c.getColumnIndexOrThrow("buzzer_alert")) == 1,
                        mode = c.getString(c.getColumnIndexOrThrow("mode")),
                        sourceDevice = c.getString(c.getColumnIndexOrThrow("source_device")),
                        integrityStatus = integrity,
                        isBufferedFromMcu = c.getInt(c.getColumnIndexOrThrow("is_buffered_mcu")) == 1,
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
                        synced = c.getInt(c.getColumnIndexOrThrow("synced")) == 1
                    )
                )
            }
        }
        return list
    }

    fun getPendingTelemetryBatch(limit: Int = 50): List<TelemetryData> {
        val list = mutableListOf<TelemetryData>()
        val cursor = readableDatabase.query(
            TABLE_TELEMETRY,
            null,
            "synced = 0",
            null,
            null,
            null,
            "timestamp ASC",
            limit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                val integrityName = c.getString(c.getColumnIndexOrThrow("integrity_status"))
                val integrity = try {
                    TelemetryProtocol.IntegrityStatus.valueOf(integrityName)
                } catch (_: Exception) {
                    TelemetryProtocol.IntegrityStatus.LEGACY_UNVERIFIED
                }
                list.add(
                    TelemetryData(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        tempC = c.getInt(c.getColumnIndexOrThrow("temp_c")),
                        humedad = c.getInt(c.getColumnIndexOrThrow("humedad")),
                        nivelLuz = c.getInt(c.getColumnIndexOrThrow("nivel_luz")),
                        servoStateOverride = c.getInt(c.getColumnIndexOrThrow("servo_open")) == 1,
                        ledStateOverride = c.getInt(c.getColumnIndexOrThrow("led_on")) == 1,
                        buzzerStateOverride = c.getInt(c.getColumnIndexOrThrow("buzzer_alert")) == 1,
                        mode = c.getString(c.getColumnIndexOrThrow("mode")),
                        sourceDevice = c.getString(c.getColumnIndexOrThrow("source_device")),
                        integrityStatus = integrity,
                        isBufferedFromMcu = c.getInt(c.getColumnIndexOrThrow("is_buffered_mcu")) == 1,
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
                        synced = false
                    )
                )
            }
        }
        return list
    }

    fun markTelemetryAsSynced(ids: List<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("synced", 1)
                put("synced_at", now)
            }
            for (id in ids) {
                db.update(TABLE_TELEMETRY, cv, "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertCommandLog(username: String, commandCode: String, rawFrame: String, ackStatus: String = "ENVIADO"): Long {
        val cv = ContentValues().apply {
            put("username", username)
            put("command_code", commandCode)
            put("raw_frame", rawFrame)
            put("ack_status", ackStatus)
            put("timestamp", System.currentTimeMillis())
            put("synced", 0)
        }
        return writableDatabase.insert(TABLE_COMMANDS, null, cv)
    }

    fun updateLastCommandAck(commandCode: String, ackStatus: String) {
        val db = writableDatabase
        db.execSQL(
            """
            UPDATE $TABLE_COMMANDS
            SET ack_status = ?
            WHERE id = (
                SELECT id FROM $TABLE_COMMANDS
                WHERE command_code = ?
                ORDER BY timestamp DESC
                LIMIT 1
            )
            """.trimIndent(),
            arrayOf(ackStatus, commandCode)
        )
    }

    fun getRecentCommands(limit: Int = 40): List<CommandRecord> {
        val list = mutableListOf<CommandRecord>()
        val cursor = readableDatabase.query(
            TABLE_COMMANDS,
            null,
            null,
            null,
            null,
            null,
            "timestamp DESC",
            limit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(
                    CommandRecord(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        username = c.getString(c.getColumnIndexOrThrow("username")),
                        commandCode = c.getString(c.getColumnIndexOrThrow("command_code")),
                        rawFrame = c.getString(c.getColumnIndexOrThrow("raw_frame")),
                        ackStatus = c.getString(c.getColumnIndexOrThrow("ack_status")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp"))
                    )
                )
            }
        }
        return list
    }

    fun logSecurityEvent(eventType: String, username: String, detail: String, severity: String = "INFO") {
        insertAuditInternal(writableDatabase, eventType, username, detail, severity)
    }

    private fun insertAuditInternal(
        db: SQLiteDatabase,
        eventType: String,
        username: String,
        detail: String,
        severity: String
    ) {
        val cv = ContentValues().apply {
            put("event_type", eventType)
            put("username", username)
            put("detail", detail)
            put("severity", severity)
            put("timestamp", System.currentTimeMillis())
        }
        db.insert(TABLE_AUDIT, null, cv)
    }

    fun getRecentAuditLogs(limit: Int = 50): List<AuditRecord> {
        val list = mutableListOf<AuditRecord>()
        val cursor = readableDatabase.query(
            TABLE_AUDIT,
            null,
            null,
            null,
            null,
            null,
            "timestamp DESC",
            limit.toString()
        )
        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(
                    AuditRecord(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        eventType = c.getString(c.getColumnIndexOrThrow("event_type")),
                        username = c.getString(c.getColumnIndexOrThrow("username")),
                        detail = c.getString(c.getColumnIndexOrThrow("detail")),
                        severity = c.getString(c.getColumnIndexOrThrow("severity")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp"))
                    )
                )
            }
        }
        return list
    }

    fun getStorageMetrics(): StorageMetrics {
        val db = readableDatabase
        val totalTelemetry = countRows(db, TABLE_TELEMETRY)
        val pendingSync = countRows(db, TABLE_TELEMETRY, "synced = 0")
        val syncedCount = totalTelemetry - pendingSync
        val totalCommands = countRows(db, TABLE_COMMANDS)
        val totalAudit = countRows(db, TABLE_AUDIT)
        val dbFile = appContext.getDatabasePath(DATABASE_NAME)
        val sizeBytes = if (dbFile.exists()) dbFile.length() else 0L
        return StorageMetrics(
            totalTelemetry = totalTelemetry,
            pendingSync = pendingSync,
            syncedCount = syncedCount,
            totalCommands = totalCommands,
            totalAuditEvents = totalAudit,
            dbSizeBytes = sizeBytes
        )
    }

    /**
     * Genera un paquete JSON firmado con SHA-256 para exportación/auditoría ISO 27400.
     * Aplica seudonimización sobre identificadores personales antes de exportar.
     */
    fun exportAuditReportJson(): String {
        val root = JSONObject()
        val metrics = getStorageMetrics()
        root.put("system", "AgroSmart IoT - TI3V42")
        root.put("standard", "ISO/IEC 27400")
        root.put("exportedAt", System.currentTimeMillis())
        root.put("totalRecords", metrics.totalTelemetry)
        root.put("pendingSync", metrics.pendingSync)
        root.put("dbSizeBytes", metrics.dbSizeBytes)

        val telemetryArr = JSONArray()
        for (t in getRecentTelemetry(25)) {
            telemetryArr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("tempC", t.tempC)
                    put("humedad", t.humedad)
                    put("nivelLuz", t.nivelLuz)
                    put("mode", t.mode)
                    put("servoOpen", t.isServoOpen)
                    put("ledOn", t.isLedOn)
                    put("buzzerAlert", t.isBuzzerAlert)
                    put("integrity", t.integrityStatus.name)
                    put("fromMcuBuffer", t.isBufferedFromMcu)
                    put("synced", t.synced)
                    put("timestamp", t.timestamp)
                }
            )
        }
        root.put("telemetrySample", telemetryArr)

        val auditArr = JSONArray()
        for (a in getRecentAuditLogs(25)) {
            auditArr.put(
                JSONObject().apply {
                    put("event", a.eventType)
                    put("operatorPseudonym", SecurityManager.maskIdentifier(a.username))
                    put("severity", a.severity)
                    put("detail", a.detail)
                    put("timestamp", a.timestamp)
                }
            )
        }
        root.put("securityAudit", auditArr)

        val bodyString = root.toString()
        root.put("payloadSha256", SecurityManager.sha256Hex(bodyString))
        return root.toString(2)
    }

    private fun countRows(db: SQLiteDatabase, table: String, whereClause: String? = null): Int {
        val sql = if (whereClause == null) "SELECT COUNT(*) FROM $table" else "SELECT COUNT(*) FROM $table WHERE $whereClause"
        db.rawQuery(sql, null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }
}
