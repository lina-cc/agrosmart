# Guía de Demostración y Defensa en Clase — ES2 AgroSmart IoT (TI3V42)

**Integrantes:** Oscar Hernández — Catalina Caris  
**Docente:** Emilio Soto  
**Criterios cubiertos en exposición:** `2.1.1.4`, `2.1.2.7`, `2.1.4.12`, `2.1.4.13`, `2.1.4.14`, `2.1.4.15`.

---

## 1. Guión paso a paso para la Demostración en Vivo (5–7 minutos)

### Paso A — Autenticación y Seguridad ISO 27400 (`2.1.3.10`, `2.1.4.14`)
1. Abrir **AgroSmart IoT** (`SplashActivity` → `LoginActivity`).
2. **Mostrar protección contra fuerza bruta / política de contraseñas:**
   - Intentar ingresar con una contraseña incorrecta → mostrar mensaje de intentos restantes y registro en auditoría.
   - Abrir **"Registrar Nuevo Operario / Admin"** → probar una contraseña débil (ej. `12345`) para mostrar rechazo de política ISO 27400.
3. Presionar **"Autocompletar Admin"** (`admin` / `AgroAdmin2026!`) e ingresar al Dashboard (`MainActivity`).
   - Explicar que las contraseñas jamás se guardan en texto plano: se derivan con **PBKDF2-HMAC-SHA256 (10.000 iteraciones + salt 16 B)** y la sesión/MAC se cifran con **Android KeyStore (AES-256-GCM)**.

### Paso B — Conectividad Inalámbrica y Comunicación Serial Bidireccional (`2.1.4.12`, `3.1.2.20–21`, `3.1.3.23–24`)
Elige el escenario disponible en aula:
- **Opción 1 (Hardware Arduino + HC-05):**
  1. Presionar **"Conectar Bluetooth"** → seleccionar `AgroSmart_HC05`.
  2. Mostrar llegada en vivo de tramas `<T:...,H:...,L:...*CK:XX>` y actualización inmediata de sensores y actuadores.
- **Opción 2 (Dos dispositivos Android — Guía Sección II):**
  1. Emparejar previamente ambos teléfonos por Bluetooth en Ajustes de Android.
  2. En el **Teléfono #2**, entrar a la app y tocar **"Modo Nodo (2° Android)"** → **"Iniciar Servidor Bluetooth SPP"**.
  3. En el **Teléfono #1 (Controlador)**, tocar **"Conectar Bluetooth"** y elegir el Teléfono #2.
  4. Mover los sliders de Temperatura/Humedad/Luz en el Teléfono #2 y mostrar el cambio instantáneo en el Teléfono #1.
- **Opción 3 (Demo rápida en 1 teléfono/emulador):**
  1. Activar el switch **"Simular"** → genera ciclos reales con tramas firmadas con CRC-8.

**Demostrar envío bidireccional (TX → RX):**
1. Presionar **"Modo Manual (TX)"** → **"Enviar: Abrir 90°"** y **"Enviar: LED ON"**.
2. Señalar en la **Consola Serial** la trama saliente `[TX] <CMD:SERVO:OPEN,SEQ:...,TOK:AGRO26*CK:..>` y la respuesta `[RX ACK] SERVO:OPEN -> OK`.
3. Mostrar **RBAC**: si se ingresa como `operario` / `Campo2026!`, el botón **"Probar Buzzer"** es bloqueado por control de roles.

### Paso C — Integridad en Codificación CRC-8 (`3.1.1.16`, `3.1.1.17`)
1. Presionar el botón **"Probar Detección de Integridad (Inyectar Trama con CRC-8 Corrupto)"**.
2. Mostrar en consola el aviso `[CRC RECHAZADO] CRC-8 inválido` y cómo **los valores de sensores no se alteran** y el porcentaje de integridad y contador de errores se actualizan en pantalla.

### Paso D — Reconexión Automática, Buffer Temporal y Sincronización Externa (`3.1.1.18`, `3.1.1.19`, `3.1.2.22`)
1. Presionar **"Pedir Buffer MCU"** (`<CMD:SYNC_BUF:ALL>`) para mostrar la recuperación de tramas `[RX BUF]` almacenadas durante una desconexión.
2. Si se usa Bluetooth real/2° Android, apagar un momento el nodo o desconectar el enlace → mostrar el **Watchdog Failsafe** y la **Reconexión Automática con Backoff Exponencial** (`2s → 4s → 8s → 15s → 30s`).
3. Entrar a **"SQLite y Nube HTTPS"** (`HistorySyncActivity`):
   - Mostrar la barra de capacidad del buffer SQLite (`N / 5000`, KB usados, registros pendientes).
   - **Demostrar bloqueo TLS ISO 27400:** cambiar temporalmente `https://` por `http://` y tocar **"Sincronizar Ahora"** → mostrar que la app **bloquea** el tráfico sin cifrar (`TLS_REJECTED`).
   - Restaurar `https://...` y tocar **"Sincronizar Ahora"** → los pendientes pasan de `LOCAL` a `CLOUD` con resumen **SHA-256**.
   - Cambiar entre pestañas **Telemetría**, **ISO 27400** y **Comandos TX**, y tocar **"Exportar JSON"** para mostrar la auditoría firmada y seudonimizada.

### Paso E — Optimización Energética (`3.1.3.25`)
1. Volver al Dashboard y tocar el botón de perfil energético (`Normal 1.5s` → `Eco 5s` → `Crítico 10s`).
2. Mostrar el envío automático de `<CMD:POWER:ECO,...>` al microcontrolador, explicando la reducción de corriente de **92 mA a 54 mA (-41%)** gracias a `SLEEP_MODE_IDLE` en Arduino y la reducción de consumo en el smartphone (**4.2%/h → 2.1%/h**).

---

## 2. Banco de Preguntas Frecuentes del Docente (Respuestas Precisas)

1. **¿Por qué eligieron Bluetooth SPP en vez de Wi-Fi o MQTT?**
   > Porque el invernadero puede operar en zonas rurales sin router ni Internet estable. Bluetooth SPP (HC-05) cubre 10–30 m dentro de la nave con ~30–40 mA (hasta 3 veces menos que Wi-Fi/ESP), no expone puertos IP locales y se complementa con HTTPS/TLS solo cuando el móvil recupera red para sincronizar lotes desde SQLite.

2. **¿Por qué eligieron SQLite local para el Login en vez de Firebase Auth o MySQL?**
   > Por disponibilidad operacional offline-first: un agricultor necesita operar el invernadero aunque no tenga señal celular. SQLite ofrece persistencia transaccional local segura porque aplicamos PBKDF2-HMAC-SHA256 con salt de 16 bytes, comparación en tiempo constante y bloqueo por fuerza bruta, manteniendo sincronización HTTPS externa para la telemetría.

3. **¿Cómo aseguran que las contraseñas y sesiones cumplen ISO/IEC 27400?**
   > Jamás se guardan contraseñas en claro; el hash PBKDF2 (10.000 iteraciones) se almacena con salt único por usuario; los tokens de sesión, la MAC Bluetooth y la URL externa se cifran con **AES-256-GCM en Android KeyStore**; se deshabilitó `allowBackup` y `usesCleartextTraffic` en el manifiesto; y las sesiones caducan tras 15 minutos de inactividad.

4. **¿Cómo garantizan la integridad de los datos seriales entre Arduino y Android?**
   > Cada trama lleva delimitadores `<...>` y un checksum **CRC-8 estándar SMBus (polinomio `0x07`)** calculado exactamente igual en Kotlin (`TelemetryProtocol.kt`) y en C++ (`crc8_calc()` en Arduino). Además, los comandos entrantes al microcontrolador validan el token `TOK:AGRO26` y límites físicos (`-40..85 °C`, `0..100%`, `0..1023`). Si un solo bit cambia, la trama se descarta y se audita.

5. **¿Cómo protegen los datos personales durante la conexión (`3.1.4.27`)?**
   > Aplicamos minimización y seudonimización: sobre Bluetooth nunca viajan datos personales del usuario (solo variables físicas y token técnico), `BLUETOOTH_SCAN` declara `neverForLocation` en Android 12+ para no recolectar ubicación, y en la sincronización HTTPS/JSON el operario se envía seudonimizado (`o***r`).

6. **¿Cuántos datos caben en el almacenamiento temporal si se corta la conexión (`3.1.1.19`)?**
   > En el **Arduino Uno** (2 KB de SRAM), reservamos un buffer circular FIFO de **32 tramas × 10 bytes = 320 bytes** (15.6% de la SRAM), dando 48 s en Normal, **2.67 min en Eco** y **5.33 min en Crítico**, más respaldo no volátil de alertas en EEPROM. En **Android (SQLite)**, el buffer FIFO almacena hasta **5.000 registros (~500 KB)**, logrando **2.08 h en Normal, 6.94 h en Eco y 13.89 h en Crítico**.

7. **¿Qué pasa si se cae la comunicación en medio de una ola de calor (`3.1.4.28`)?**
   > Actúa nuestro plan de contingencia en dos capas: el Arduino detecta falta de `PING` tras 10 s, vuelve automáticamente a modo `AUTO` para seguir ventilando de forma autónoma y guarda las lecturas en su ring buffer SRAM; en paralelo, la app activa alerta Failsafe a los 5 s e intenta reconexión automática con backoff exponencial; al reconectar, ejecuta `SYNC_BUF:ALL` sin perder trazabilidad.

8. **¿Cómo garantizan compatibilidad con distintas versiones de Android y hardware (`3.1.4.29`)?**
   > `minSdk 24` (Android 7.0) hasta `targetSdk 34` (Android 14+, >98% del parque móvil). Bifurcamos permisos Bluetooth en runtime para `SDK >= 31` vs `<= 30`, implementamos PBKDF2-HMAC-SHA256 sobre `Mac("HmacSHA256")` (compatible desde API 1, evitando la limitación de `SecretKeyFactory` en API 24–25), usamos 100% Kotlin/JVM puro (compatible con `arm64-v8a`, `armeabi-v7a`, `x86_64`) y declaramos `bluetooth required=false`.
