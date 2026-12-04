# 🌱 AgroSmart IoT - Aplicación Móvil Android

Aplicación móvil desarrollada para la asignatura **Aplicaciones Móviles para IoT (TI3V42)** en base al proyecto **AgroSmart IoT: Automatización de Microclima para Invernadero**.

## 📱 Características Principales

1. **Monitoreo de Telemetría en Tiempo Real (Arduino #1)**:
   - **Temperatura (°C)**: TMP36 (A0). Indica si el clima es óptimo (18°C-28°C), riesgo de helada (<10°C) o golpe de calor (>28°C / >38°C).
   - **Humedad Relativa (%)**: Potenciómetro simulador (A1). Rango 0-100%, óptimo 40-75%, exceso >75%.
   - **Radiación Solar (LDR)**: Cuentas ADC 0-1023 (A2). Detecta penumbra / noche (<300).

2. **Supervisión de Actuadores Ciberfísicos (Arduino #2)**:
   - **Tragaluz / Ventilación**: Servomotor SG90 (Pin D9) -> Abierto 90° si Temp > 28°C o Humedad > 75%, Cerrado 0° en caso contrario.
   - **Iluminación Fotosintética**: LED UV (Pin D13) -> Encendido si Luz < 300.
   - **Alarma Acústica Preventiva**: Buzzer Piezoeléctrico (Pin D8) -> Alerta sonora si Temp < 10°C o Temp > 38°C.

3. **Mecanismo Failsafe (Seguridad)**:
   - Watchdog automático: Si se interrumpe la comunicación serial por más de 5 segundos, la app despliega un banner de alerta indicando modo seguro.

4. **Conectividad Bluetooth SPP**:
   - Conexión con módulos **HC-05** o **HC-06** mediante UUID estándar `00001101-0000-1000-8000-00805F9B34FB`.
   - Soporte para permisos en Android 12+ (API 31+) y versiones anteriores.

5. **Modo Simulación Integrado (Demo sin Hardware)**:
   - Switch interactivo para realizar pruebas en vivo y demostraciones evaluativas sin necesidad de tener las placas conectadas físicamente.

6. **Parser Dual de Tramas**:
   - Soporta formato delimitado oficial: `<T:24,H:68,L:720>`
   - Soporta formato Monitor Serie: `Temp: 24 °C | Humedad: 68 % | Luz (LDR): 720`

## 🚀 Cómo abrir en Android Studio

1. Abrir **Android Studio**.
2. Seleccionar **File > Open...** y elegir la carpeta `AgroSmartApp`.
3. Esperar que Gradle sincronice las dependencias (`Sync Project with Gradle Files`).
4. Conectar un teléfono Android con depuración USB activada o usar el emulador.
5. Presionar **Run 'app'** (ícono verde de Play).

