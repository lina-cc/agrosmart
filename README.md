# 🌱 AgroSmart IoT v2.0 — Aplicación Móvil Android Segura + Microcontrolador Arduino

Proyecto integral de la asignatura **Aplicaciones Móviles para IoT (TI3V42 — INACAP)** desarrollado por **Oscar Hernández** y **Catalina Caris** (Docente: **Emilio Soto**).

Automatiza el monitoreo y control bidireccional del microclima de invernaderos agrícolas (tomate y pimentón) integrando una aplicación **Android en Kotlin** y **microcontroladores Arduino Uno R3 + Bluetooth HC-05** bajo lineamientos **ISO/IEC 27400**.

![Arquitectura Integral AgroSmart IoT](2da_eva/figuras/fig_arquitectura_u3.png)

---

## 📂 Estructura del Repositorio

| Carpeta / Archivo | Descripción |
|---|---|
| [`AgroSmartApp/`](AgroSmartApp/) | Proyecto Android Studio (AGP 9.5.1 / Gradle 9.6 / Kotlin 2.2, `minSdk 24` – `targetSdk 34`) |
| [`firmware/`](firmware/) | Sketches Arduino Uno R3 (`.ino`) con comunicación serial bidireccional CRC-8, buffer circular SRAM/EEPROM y bajo consumo (`avr/sleep.h`) |
| [`mockups/`](mockups/) | 6 mockups UI actualizados: Splash, Login ISO 27400, Dashboard bidireccional, Bluetooth/Nodo 2° Android, Historial/Sync HTTPS y Consola CRC-8 |
| [`2da_eva/`](2da_eva/) | Entregables Evaluación Sumativa ES2: [Informe Técnico (.docx)](2da_eva/Informe_Sumativa_ES2_AgroSmart_IoT.docx), [Guía de Defensa](2da_eva/GUIA_DEFENSA_CLASE.md), [Link AAI (.txt)](2da_eva/ENTREGA_AAI_GITHUB.txt), figuras y rúbrica |

---

## ✨ Capacidades Implementadas (Evaluación Sumativa Unidades 2 y 3)

- **Autenticación y Seguridad ISO/IEC 27400 (`security/`):**
  - Login y registro local offline en **SQLite** con **PBKDF2-HMAC-SHA256** (10.000 iteraciones + salt aleatorio 128 bits, comparación en tiempo constante).
  - Cifrado de sesión, MAC Bluetooth y endpoint externo mediante **Android KeyStore (AES-256-GCM)**.
  - Control de acceso por roles (**RBAC**: `ADMIN` / `OPERARIO`), política de contraseñas robustas, bloqueo 30 s tras 5 intentos fallidos, expiración de sesión (15 min) y bitácora `security_audit_log` exportable en JSON firmado con **SHA-256**.
  - Hardening de manifiesto: `allowBackup="false"`, `usesCleartextTraffic="false"` y `network_security_config.xml`.
- **Comunicación Serial Bidireccional e Integridad (`protocol/` + `firmware/`):**
  - Protocolo delimitado con verificación **CRC-8 SMBus (polinomio `0x07`)** idéntico bit a bit entre Kotlin y Arduino C++:
    - Telemetría MCU → App: `<T:24,H:68,L:720,M:A,S:0,U:0,B:0,SEQ:15*CK:XX>`
    - Comandos App → MCU: `<CMD:SERVO:OPEN,SEQ:4,TOK:AGRO26*CK:XX>`
    - Confirmación MCU → App: `<ACK:SERVO:OPEN,OK,SEQ:4*CK:XX>`
    - Recuperación de buffer offline MCU: `<BUF:T:29,H:77,L:290,...*CK:XX>`
  - Rechazo automático de tramas corruptas o fuera de rango físico + botón interactivo de prueba de corrupción en vivo.
- **Conectividad Versátil y Reconexión Automática (`BluetoothManager.kt`, `NodeServerActivity.kt`):**
  - Enlace **Bluetooth SPP (HC-05/HC-06)** con reconexión automática por **backoff exponencial** (`2s → 4s → 8s → 15s → 30s`) y sincronización automática del buffer MCU al reconectar.
  - **Modo Nodo IoT (2° Android):** servidor RFCOMM integrado para demostración en vivo entre **dos teléfonos Android** (sin necesidad de hardware físico), además del **Modo Simulación** en un solo dispositivo.
- **Almacenamiento Temporal + Sincronización Externa HTTPS/TLS (`data/`):**
  - Buffer local SQLite FIFO (hasta **5.000 registros ≈ 500 KB**, autonomía offline de 2,1 h a 13,9 h según perfil) + ring buffer SRAM en Arduino (**32 muestras = 320 B**) y respaldo de alertas críticas en EEPROM.
  - Sincronización automática vía `ConnectivityManager.NetworkCallback` hacia endpoint **HTTPS/TLS** (Firebase Realtime DB REST o API MySQL, bloqueando `http://`) con firma `X-Payload-SHA256` y Modo Demo Cloud HTTPS para aula.
- **Optimización Energética (`power/PowerProfileManager.kt` + `avr/sleep.h`):**
  - Perfiles **Normal (1.5 s)**, **Eco (5 s)** y **Crítico (10 s)** coordinados entre el smartphone y el Arduino (`<CMD:POWER:...>`), reduciendo consumo del nodo de **92 mA a 38–54 mA** y la descarga móvil de **4,2%/h a 1,2–2,1%/h**.

---

## 🔑 Credenciales de Prueba (Pre-cargadas en SQLite)

| Rol | Usuario | Contraseña | Permisos |
|---|---|---|---|
| **ADMIN** | `admin` | `AgroAdmin2026!` | Control completo, override manual, prueba de alarma, sync y auditoría |
| **OPERARIO** | `operario` | `Campo2026!` | Monitoreo, control operativo y consulta de historial (restringido en acciones críticas RBAC) |

---

## 🚀 Cómo Compilar y Ejecutar

1. Abrir **Android Studio** → **File > Open...** → seleccionar `AgroSmartApp`.
2. Esperar la sincronización de Gradle (`Gradle 9.6` / `AGP 9.5.1`).
3. Ejecutar pruebas unitarias (`./gradlew testDebugUnitTest`) o desplegar en dispositivo real/emulador Android (`API 24–34`).
4. Para hardware Arduino: cargar [`firmware/AgroSmart_Nodo_Integrado_U3/AgroSmart_Nodo_Integrado_U3.ino`](firmware/AgroSmart_Nodo_Integrado_U3/AgroSmart_Nodo_Integrado_U3.ino) desde Arduino IDE (ver pinout y divisor 3.3V para HC-05 en [`firmware/README.md`](firmware/README.md)).
