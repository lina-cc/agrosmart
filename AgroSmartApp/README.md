# 🌱 AgroSmartApp v2.0 — Aplicación Móvil Android (Kotlin)

Aplicación Android desarrollada para la Evaluación Sumativa de Unidades 2 y 3 (**TI3V42 — Aplicaciones Móviles para IoT**).

## 🧱 Arquitectura de Paquetes

```text
app/src/main/java/com/agrosmart/iot/
├── SplashActivity.kt             # Inicialización segura y verificación de sesión cifrada
├── LoginActivity.kt              # Autenticación PBKDF2-SHA256, registro y bloqueo fuerza bruta
├── MainActivity.kt               # Dashboard microclima, control bidireccional TX/RX, Failsafe y energía
├── HistorySyncActivity.kt        # Capacidad SQLite, sincronización HTTPS/TLS y visor ISO 27400
├── NodeServerActivity.kt         # Servidor Bluetooth SPP para demostración entre 2 teléfonos Android
├── BluetoothManager.kt           # Cliente/Servidor RFCOMM SPP + reconexión automática backoff + heartbeat
├── TelemetryData.kt              # Modelo de telemetría y reglas ciberfísicas
├── security/
│   ├── SecurityManager.kt        # PBKDF2-HMAC-SHA256 (API 24+), AndroidKeyStore AES-256-GCM, SHA-256
│   └── SessionManager.kt         # Sesión cifrada, RBAC y expiración por inactividad (15 min)
├── protocol/
│   └── TelemetryProtocol.kt      # CRC-8 (0x07), parser RX/ACK/CMD/BUF y sanitización de rangos
├── data/
│   ├── AgroSmartDbHelper.kt      # SQLite (users, telemetry_buffer FIFO 5.000, command_log, audit_log)
│   └── ExternalSyncManager.kt    # Sync automático HTTPS/TLS vía NetworkCallback + Demo Cloud Mode
└── power/
    └── PowerProfileManager.kt    # Monitoreo de batería Android + perfiles Normal (1.5s), Eco (5s), Crítico (10s)
```

## 🧪 Pruebas Unitarias (`app/src/test/`)

- `TelemetryProtocolTest.kt`: vector SMBus CRC-8 (`"123456789" -> 0xF4`), rechazo de tramas corruptas y valores fuera de rango, round-trip de comandos/ACK, tramas `<BUF:...>` y retrocompatibilidad Ev1.
- `SecurityManagerTest.kt`: hashing/verificación PBKDF2-HMAC-SHA256, política de contraseñas ISO 27400, bloqueo de URLs `http://` y seudonimización de datos personales.

## 📱 Compatibilidad y Seguridad

- **SDK:** `minSdk = 24` (Android 7.0 Nougat) — `targetSdk = 34` (Android 14+).
- **Permisos Bluetooth:** `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN (neverForLocation)` y `BLUETOOTH_ADVERTISE` en API 31+; permisos clásicos limitados a `maxSdkVersion="30"`.
- **Hardening:** `android:allowBackup="false"`, `android:usesCleartextTraffic="false"` y `res/xml/network_security_config.xml`.

## 🔑 Cuentas Pre-registradas

- **Admin:** `admin` / `AgroAdmin2026!`
- **Operario:** `operario` / `Campo2026!`
