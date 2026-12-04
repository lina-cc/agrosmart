# Firmware Microcontrolador AgroSmart IoT (Unidad 3 - TI3V42)

Esta carpeta contiene el código fuente listo para cargar en **Arduino Uno R3 (ATmega328P)** desde Arduino IDE o simular en Tinkercad Circuits.

## Sketches incluidos

1. **[AgroSmart_Nodo_Integrado_U3.ino](AgroSmart_Nodo_Integrado_U3/AgroSmart_Nodo_Integrado_U3.ino)** *(Recomendado para demo física con 1 Arduino + HC-05 + App Android)*:
   - Integra sensores (`TMP36`, humedad, `LDR`), actuadores (`Servo SG90`, `LED UV`, `Buzzer`), Bluetooth `HC-05` (`SoftwareSerial` D10/D11 a 9600 bps) y espejo USB.
   - **Comunicación serial bidireccional con CRC-8 (polinomio `0x07`)** y validación de token `TOK:AGRO26`.
   - **Buffer circular offline en SRAM (32 muestras = 320 bytes)** + registro persistente de alertas críticas en **EEPROM**.
   - **Optimización energética** mediante `SLEEP_MODE_IDLE` (`avr/sleep.h`) y perfiles dinámicos `NORMAL (1.5s)`, `ECO (5s)` y `LOW (10s)`.

2. **Arquitectura Dual (continuidad directa de Evaluación 1)**:
   - [AgroSmart_Dual_Arduino1_Campo.ino](AgroSmart_Dual_Arduino1_Campo/AgroSmart_Dual_Arduino1_Campo.ino): Estación de Campo (sensores, CRC-8, ring buffer SRAM, perfiles de energía).
   - [AgroSmart_Dual_Arduino2_Control.ino](AgroSmart_Dual_Arduino2_Control/AgroSmart_Dual_Arduino2_Control.ino): Estación de Control (actuadores, recepción de comandos desde App vía HC-05, ACK y Failsafe 5 s).

## Asignación de pines (Pinout)

| Componente | Pin Arduino Uno | Notas eléctricas |
|---|---|---|
| Sensor Temperatura TMP36 | `A0` | Alimentación 5V, salida analógica 10 mV/°C (offset 500 mV) |
| Sensor / Potenciómetro Humedad | `A1` | Rango 0–1023 mapeado a 0–100% |
| Fotorresistencia LDR (+ 10 kΩ) | `A2` | Divisor de tensión 0–1023 cuentas ADC |
| Buzzer Piezoeléctrico | `D8` | Tono 1000 Hz si Temp < 10°C o > 38°C |
| Servomotor SG90 (Tragaluz) | `D9` | PWM 0° (cerrado) / 90° (abierto) |
| Módulo Bluetooth HC-05 (TX) | `D10` | `SoftwareSerial` RX (3.3V reconocido como HIGH por ATmega328P) |
| Módulo Bluetooth HC-05 (RX) | `D11` | **Usar divisor resistivo 1 kΩ + 2 kΩ** para bajar 5V a 3.3V |
| LED UV Fotosintético (+ 220 Ω) | `D13` | Encendido automático si Luz < 300 cuentas ADC |

## Hardening recomendado para módulo HC-05 (Modo AT, ISO 27400)

```text
AT+NAME=AgroSmart_HC05
AT+PSWD="4829"
AT+UART=9600,0,0
AT+ROLE=0
```
